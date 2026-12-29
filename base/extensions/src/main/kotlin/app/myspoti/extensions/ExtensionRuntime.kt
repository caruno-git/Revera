package app.myspoti.extensions

import org.mozilla.javascript.Script

/** An extension that failed: its script threw, ran out of time, or answered something unusable. */
open class ExtensionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The script ran past its time limit (a slow phone, a cold start), as opposed to an error of its own. */
class ExtensionTimeout(message: String, cause: Throwable? = null) : ExtensionException(message, cause)

/**
 * The script took the sandbox down (out of memory, a stack overflow, any other Error): the app
 * turns the extension off with this reason and keeps running. Not a failure to retry.
 */
class ExtensionFault(message: String, cause: Throwable? = null) : ExtensionException(message, cause)

/** The call never started: the extension was still busy with earlier ones. Not the extension's fault. */
class ExtensionBusy(message: String) : ExtensionException(message)

/**
 * One extension, running. Its script lives in its own Rhino scope on its own thread, sees only
 * `myspoti` (prelude.js) and the standard objects without Java, and every call it makes to the
 * app is checked here against the actions the user granted, a subset of what its manifest
 * declares ([Manifest.declared]). While a protected surface is on screen ([guard]), the hooks the
 * app draws (blocks, page, taps) answer nothing.
 *
 * Limits: [Limits.loadMs] to run its top level (compiling it is not counted), a per-call time limit
 * given by the caller (counted in script instructions, so a loop cannot hold the thread),
 * [Limits.requestsPerMinute] network requests, [Limits.storageChars] of storage,
 * [Limits.spotifyCallsPerMinute] `myspoti.spotify` calls. A call that runs over is abandoned; the
 * next one waits behind it on the extension's thread, never on the app's.
 */
class ExtensionRuntime(
    val manifest: Manifest,
    private val script: String,
    private val host: Host,
    /** Ask keys the user accepted ([Ask.key]); keys of before actions are mapped ([Action.migrateGranted]). */
    grantedKeys: Set<String>,
    private val limits: Limits = Limits(),
    private val guard: SurfaceGuard = SurfaceGuard.app,
    private val raceChild: Boolean = false,
) : AutoCloseable {
    data class Limits(
        /** Running the script's top level, counted once it is compiled. */
        val loadMs: Long = 3_000,
        /** Compiling it: the app's work, not the script's, slow only on a busy phone (a cold start). */
        val compileMs: Long = 20_000,
        val requestsPerMinute: Int = 120,
        val spotifyCallsPerMinute: Int = 60,
        /** How long the user has to answer a confirmation; no answer is a refusal. */
        val confirmMs: Long = 120_000,
        /** The biggest answer a Spotify call gives the script. */
        val spotifyResultChars: Int = 2 * 1024 * 1024,
        val storageChars: Int = 512 * 1024,
        /** `myspoti.attest.sign` calls. */
        val attestSignsPerMinute: Int = 120,
        /** `myspoti.attest.enroll` calls: a new key each time, and a hardware keystore that is slow to make them. */
        val attestEnrollsPerHour: Int = 5,
    )

    private val granted: Set<String> = Action.migrateGranted(grantedKeys)
    private val declared: Set<Action> = manifest.actionSet()
    private val engine = ExtRuntimeEngine(manifest.id, host, raceChild)
    private val httpLimiter = ExtSlidingWindowLimiter(limits.requestsPerMinute)
    private val spotifyLimiter = ExtSlidingWindowLimiter(limits.spotifyCallsPerMinute)
    private val notifyLimiter = ExtSlidingWindowLimiter(MAX_NOTIFY_PER_HOUR, 3_600_000L)

    private var precompiled: Script? = null
    @Volatile private var compiledMain: Script? = null

    private val network = ExtRuntimeNetworkBridge(
        manifest = manifest,
        host = host,
        granted = granted,
        declared = declared,
        limits = limits,
        raceChild = raceChild,
        engine = engine,
        httpLimiter = httpLimiter,
        notifyLimiter = notifyLimiter,
        need = ::need,
        createRaceChild = { sharedHost, keys ->
            ExtensionRuntime(manifest, script, sharedHost, keys, limits, guard, raceChild = true).also {
                it.precompiled = compiledMain
            }
        },
    )

    private val spotify = ExtRuntimeSpotifyBridge(
        manifest = manifest,
        host = host,
        limits = limits,
        engine = engine,
        spotifyLimiter = spotifyLimiter,
        need = ::need,
    )

    private val hostBridge = ExtRuntimeHostBridge(
        manifest = manifest,
        host = host,
        declared = declared,
        limits = limits,
        guard = guard,
        engine = engine,
        network = network,
        spotify = spotify,
        notifyLimiter = notifyLimiter,
        hasAction = ::has,
        need = ::need,
    )

    /** Whether [a] is in the manifest and granted. */
    fun has(a: Action): Boolean = a in declared && (a.key in granted || (a == Action.NETWORK && Action.NETWORK_ANY in granted))

    /** The last failure, for the extension's page ("this extension failed: …"). */
    val lastError: String? get() = engine.lastError

    /** Set when the script crashed the sandbox ([ExtensionFault]): every later call is refused. */
    val faulted: String? get() = engine.faulted

    /** Whether [close] ran: a call it cut short is not the script's failure. */
    val closed: Boolean get() = engine.closed

    /** Loads the script. Throws [ExtensionException] when it does not load. */
    fun start() {
        // Compiling is not the script's time: on a phone busy starting the app it alone can take
        // seconds, and an extension was turned off for it. [Limits.loadMs] counts its top level only.
        val main = precompiled ?: engine.compile(script, manifest.main, limits.compileMs).also { compiledMain = it }
        engine.load(main, limits.loadMs, hostBridge::createHostObject)
    }

    /** Whether the user lets the script provide [hook] (its action declared and granted; `tap`: any drawn action; `status`: always). */
    fun provides(hook: Hook): Boolean = hook.free || (hook.action?.let(::has) ?: Action.BLOCKS.any(::has))

    /**
     * Calls the script's [hook] with [inputJson]; its answer as JSON text, or null when it has
     * none. Throws [ExtensionException] on failure or after [timeoutMs]. A drawn hook answers
     * nothing while a protected surface is on screen.
     */
    fun call(hook: Hook, inputJson: String, timeoutMs: Long): String? {
        faulted?.let { throw ExtensionFault("turned off: $it") }
        if (!provides(hook)) return null
        if (hook.drawn && guard.suspended) return null
        val out = engine.dispatch("hook", hook.key, inputJson, timeoutMs)
        if (out != null) network.checkMedia(hook, out)
        return out
    }

    /** Whether the script listens to [event] and may receive it (so the app can skip the work). */
    fun listens(event: String): Boolean = hostBridge.isListening(event) && EVENTS[event]?.let(::has) == true

    /**
     * Delivers an app event (the listeners' answers are ignored). One still waiting its turn after
     * [timeoutMs] (a long hook call held the extension's thread) is dropped quietly: not the
     * script's failure, nothing logged and no [lastError].
     */
    fun emit(event: String, inputJson: String, timeoutMs: Long = 3_000) {
        if (faulted != null) return
        if (EVENTS[event]?.let(::has) != true) return
        runCatching { engine.dispatch("event", event, inputJson, timeoutMs, quietWhileQueued = true) }
    }

    override fun close() {
        engine.close()
        network.close()
    }

    private fun need(a: Action) {
        if (!has(a)) throw jsError(
            if (a in declared) "the user did not grant ${a.key}"
            else "${a.key} is not in this extension's manifest (actions)",
        )
    }

    companion object {
        const val EVENT_QUEUE = "queue"
        const val EVENT_TRACK = "track"
        /** Start, progress, pause, resume, seek, skip, end of a song (docs/extensions/API.md §3). */
        const val EVENT_PLAYBACK = "playback"
        /** A sign-in page ended ([AuthResult]). */
        const val EVENT_AUTH = "auth"
        /** The network is there after [Host.whenOnline]: the time to send what waited. */
        const val EVENT_ONLINE = "online"
        /**
         * One of its settings changed (`{ key }`), a button setting was pressed (`{ key, pressed: true }`),
         * or the network changed the value of a per-network setting (`{ key, network: true }`).
         */
        const val EVENT_SETTING = "setting"
        /** Each event, and the action an extension needs to receive it. */
        val EVENTS: Map<String, Action> = mapOf(
            EVENT_QUEUE to Action.PLAYBACK_EVENTS,
            EVENT_TRACK to Action.PLAYBACK_EVENTS,
            EVENT_PLAYBACK to Action.PLAYBACK_EVENTS,
            EVENT_AUTH to Action.WEBVIEW_AUTH,
            EVENT_ONLINE to Action.NETWORK,
            EVENT_SETTING to Action.SETTINGS_PAGE,
        )
        const val MAX_NOTIFY_PER_HOUR = 5
        /** `http.all`: the most requests sent together. */
        const val MAX_PARALLEL = 4
        /** `util.sleep`: a bounded synchronous backoff; never a timer or a wait on the app's main thread. */
        const val MAX_SLEEP_MS = 2_000L

        internal fun hostMatches(pattern: String, host: String): Boolean = when {
            pattern == "*" -> true
            pattern.startsWith("*.") -> host == pattern.removePrefix("*.") || host.endsWith(pattern.removePrefix("*"))
            else -> host == pattern
        }

        /** Whether [host] is a local address in any spelling (see [SafeNet]); the real check is made again when connecting. */
        internal fun isPrivate(host: String): Boolean = SafeNet.isBlockedHost(host)
    }
}
