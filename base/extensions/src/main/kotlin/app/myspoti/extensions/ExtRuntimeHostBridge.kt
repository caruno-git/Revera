package app.myspoti.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import org.mozilla.javascript.Context
import org.mozilla.javascript.LambdaFunction
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Builds the `__host` JS bridge consumed by `prelude.js` and implements the non-network,
 * non-Spotify sandbox capabilities (storage, settings, player controls, notifications, page/auth
 * hooks, attestation, lyrics codecs, and `myspoti.util`).
 */
internal class ExtRuntimeHostBridge(
    private val manifest: Manifest,
    private val host: Host,
    private val declared: Set<Action>,
    private val limits: ExtensionRuntime.Limits,
    private val guard: SurfaceGuard,
    private val engine: ExtRuntimeEngine,
    private val network: ExtRuntimeNetworkBridge,
    private val spotify: ExtRuntimeSpotifyBridge,
    private val notifyLimiter: ExtSlidingWindowLimiter,
    private val hasAction: (Action) -> Boolean,
    private val need: (Action) -> Unit,
) {
    private val id = manifest.id
    private val settingsByKey: Map<String, Setting> = manifest.settings.associateBy { it.key }
    private val listening: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val attestSignLimiter = ExtSlidingWindowLimiter(limits.attestSignsPerMinute)
    private val attestEnrollLimiter = ExtSlidingWindowLimiter(limits.attestEnrollsPerHour, 3_600_000L)
    private val providerLimiter = ExtSlidingWindowLimiter(ProviderBridge.MAX_PROVIDER_CALLS_PER_MINUTE)

    fun isListening(event: String): Boolean = event in listening

    fun createHostObject(cx: Context, s: Scriptable): Scriptable {
        val o = cx.newObject(s)
        fun def(name: String, length: Int, fn: (Array<Any?>) -> Any?) =
            ScriptableObject.putProperty(o, name, LambdaFunction(s, name, length) { _, _, _, args -> fn(args) ?: Undefined.instance })
        fun str(args: Array<Any?>, i: Int): String =
            args.getOrNull(i)?.takeUnless { it is Undefined }?.let { Context.toString(it) }.orEmpty()

        def("info", 0) {
            ExtJson.encodeToString(
                Info.serializer(),
                Info(manifest.id, manifest.name, manifest.version, hasAction(Action.PLAYBACK_MIRROR), hasAction(Action.ATTEST), host.supportsLyricsCodecs),
            )
        }
        // No action needed; a host that fails or answers nothing gives the JVM's, never "".
        def("locale", 0) { runCatching { host.locale() }.getOrNull()?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag() }
        def("mayProvide", 1) { a -> mayProvide(str(a, 0)); null }
        def("mayListen", 1) { a -> mayListen(str(a, 0)); null }
        def("http", 1) { a -> network.http(str(a, 0)) }
        def("httpAll", 1) { a -> network.httpAll(str(a, 0)) }
        def("sourceRace", 3) { a -> network.sourceRace(str(a, 0), str(a, 1), str(a, 2)) }
        def("storageGet", 1) { a -> need(Action.STORAGE); host.storage(id).get(str(a, 0)) }
        def("storageSet", 2) { a -> storageSet(str(a, 0), str(a, 1)); null }
        def("storageRemove", 1) { a -> need(Action.STORAGE); host.storage(id).remove(str(a, 0)); null }
        def("setting", 1) { a -> readSetting(str(a, 0)) }
        def("nowPlaying", 0) { need(Action.PLAYBACK_EVENTS); host.nowPlaying() }
        def("control", 2) { a -> control(str(a, 0), a.getOrNull(1)) }
        def("notify", 1) { a -> notify(str(a, 0)); null }
        def("refresh", 1) { a -> refresh(str(a, 0)); null }
        def("pagePost", 1) { a -> pagePost(str(a, 0)); null }
        def("authOpen", 2) { a -> authOpen(str(a, 0), str(a, 1), a.getOrNull(2) == true) }
        def("attestEnroll", 1) { a -> attestEnroll(str(a, 0)) }
        def("attestPublicKey", 0) { attest().let { at -> ExtJson.encodeToString(String.serializer().nullable, at.publicKey(id)) } }
        def("attestSign", 1) { a -> attestSign(str(a, 0)) }
        def("attestReset", 0) { attest().reset(id); null }
        def("whenOnline", 0) { need(Action.NETWORK); host.whenOnline(id); null }
        def("log", 1) { a -> host.log(id, str(a, 0).take(2_000)); null }
        def("lyricsCodec", 2) { a -> lyricsCodec(str(a, 0), str(a, 1)) }
        def("util", 2) { a -> util(str(a, 0), str(a, 1)) }
        def("spotifyMethods", 0) { spotify.methodsJson() }
        def("spotify", 3) { a -> spotify.call(str(a, 0), str(a, 1), str(a, 2)) }
        def("providerHttp", 1) { a ->
            need(Action.PROVIDER_API)
            ProviderBridge.http(
                id,
                host,
                str(a, 0),
                network::refusal,
                engine::leftMs,
                engine::remainingMs,
                providerLimiter,
                { ExtTimeLimit() },
                ::jsError,
            )
        }
        def("providerSession", 0) { need(Action.PROVIDER_API); ProviderBridge.session(id, host, ::jsError) }
        def("providerAction", 2) { a ->
            need(Action.PROVIDER_API)
            val arg = a.getOrNull(1)?.takeUnless { it === Undefined.instance }?.let { Context.toString(it) }
            ProviderBridge.action(id, host, str(a, 0), arg, ::jsError)
        }
        return o
    }

    private fun mayProvide(key: String) {
        val hook = Hook.of(key) ?: throw jsError("unknown hook \"$key\" (known: ${Hook.entries.joinToString { it.key }})")
        val action = hook.action
        if (hook.free) return
        if (action == null) {
            if (Action.BLOCKS.none { it in declared }) {
                throw jsError("provide(\"tap\") needs an action drawn as blocks (${Action.BLOCKS.joinToString { it.key }})")
            }
        } else if (action !in declared) {
            throw jsError("provide(\"$key\") needs the ${action.key} action in the manifest")
        }
    }

    private fun mayListen(event: String) {
        val action = ExtensionRuntime.EVENTS[event]
            ?: throw jsError("unknown event \"$event\" (known: ${ExtensionRuntime.EVENTS.keys.joinToString()})")
        if (action !in declared) throw jsError("on(\"$event\") needs the ${action.key} action")
        listening += event
    }

    private fun storageSet(key: String, value: String) {
        need(Action.STORAGE)
        val store = host.storage(id)
        val after = store.size() - (store.get(key)?.let { it.length + key.length } ?: 0) + key.length + value.length
        if (after > limits.storageChars) throw jsError("storage full (${limits.storageChars / 1024} KB)")
        store.set(key, value)
    }

    private fun readSetting(key: String): String? {
        val s = settingsByKey[key]
        // A per-network setting: the value of the network the phone is on (one value, as any get).
        return if (s == null) host.setting(id, key) else s.value({ host.setting(id, it) }, s.splitsByNetwork && host.metered())
    }

    private fun control(action: String, rawArg: Any?): Boolean {
        need(Action.PLAYBACK_CONTROL)
        if (action !in CONTROLS) throw jsError("unknown player action \"$action\"")
        val arg = (rawArg as? Number)?.toLong()?.takeIf { it >= 0 }
        return host.control(id, action, arg)
    }

    private fun notify(text: String) {
        need(Action.NOTIFY)
        // A few messages an hour: a toast is not a channel to nag the user with.
        if (!notifyLimiter.tryAcquire()) {
            throw jsError("notify: at most ${ExtensionRuntime.MAX_NOTIFY_PER_HOUR} messages an hour")
        }
        host.notify(id, text.take(200))
    }

    private fun refresh(place: String) {
        if (place == "artwork") {
            need(Action.ARTWORK_PROVIDE)
            host.refresh(id, "artwork")
            return
        }
        val surface = Surface.entries.firstOrNull { it.key == place || it.key.substringBefore('.') == place }
            ?: throw jsError(
                "ui.refresh: unknown place \"$place\" (${Surface.entries.joinToString { it.key.substringBefore('.') }.split(", ").distinct().joinToString()})",
            )
        need(surface.action)
        host.refresh(id, surface.key.substringBefore('.'))
    }

    private fun pagePost(json: String) {
        need(Action.WEBVIEW_PAGE)
        if (json.length > MAX_PAGE_MESSAGE) throw jsError("page.post: message over ${MAX_PAGE_MESSAGE / 1024} KB")
        if (!guard.suspended) host.postToPage(id, json)
    }

    private fun authOpen(url: String, callback: String, hidden: Boolean): String {
        need(Action.WEBVIEW_AUTH)
        val request = try {
            AuthRequest(url, callback, hidden = hidden).checked()
        } catch (e: IllegalArgumentException) {
            throw jsError(e.message ?: "auth.open: refused")
        }
        return runCatching { host.openAuth(id, request) }
            .getOrElse { throw jsError("auth.open: ${it.message ?: it.javaClass.simpleName}") }
    }

    private fun lyricsCodec(operation: String, input: String): String {
        need(Action.LYRICS_PROVIDE)
        if (input.length > MAX_LYRICS_CODEC_INPUT) throw jsError("lyrics codec input too large")
        return host.lyricsCodec(operation, input)
    }

    /** The keys of `myspoti.attest`: the right is checked, and the host must have some. */
    private fun attest(): Attestation {
        need(Action.ATTEST)
        return host.attestation() ?: throw jsError("attest: this app cannot make hardware-backed keys here")
    }

    /** `attest.enroll(challenge)`: a new key, at most [ExtensionRuntime.Limits.attestEnrollsPerHour] an hour. */
    private fun attestEnroll(challenge: String): String {
        val at = attest()
        val bytes = challenge.toByteArray()
        if (bytes.isEmpty() || bytes.size > Attestation.MAX_CHALLENGE_BYTES) {
            throw jsError("attest.enroll: the challenge is 1 to ${Attestation.MAX_CHALLENGE_BYTES} bytes")
        }
        if (!attestEnrollLimiter.tryAcquire()) {
            throw jsError("attest.enroll: at most ${limits.attestEnrollsPerHour} an hour")
        }
        val enrollment = runCatching { at.enroll(id, bytes) }
            .getOrElse { throw jsError("attest.enroll: ${it.message ?: it.javaClass.simpleName}") }
        return ExtJson.encodeToString(Enrollment.serializer(), enrollment)
    }

    /** `attest.sign(text)`: the signature of the UTF-8 text, [ExtensionRuntime.Limits.attestSignsPerMinute] a minute. */
    private fun attestSign(text: String): String {
        val at = attest()
        val bytes = text.toByteArray()
        if (bytes.size > Attestation.MAX_SIGN_BYTES) {
            throw jsError("attest.sign: text over ${Attestation.MAX_SIGN_BYTES / 1024} KB")
        }
        attestSignLimiter.acquireOrThrow("attest.sign calls", ::jsError)
        return runCatching { at.sign(id, bytes) }
            .getOrElse { throw jsError("attest.sign: ${it.message ?: it.javaClass.simpleName}") }
    }

    private fun util(op: String, input: String): String = when (op) {
        "sleep" -> {
            val millis = input.toLongOrNull()?.takeIf { it >= 0 }?.coerceAtMost(ExtensionRuntime.MAX_SLEEP_MS)
                ?: throw jsError("util.sleep: a non-negative integer number of milliseconds")
            // A backoff is the script's time, unlike waiting for the user to confirm an action.
            if (millis >= engine.leftMs()) throw ExtTimeLimit()
            try {
                host.sleep(millis)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw ExtTimeLimit() // Neither close nor timeout may be swallowed by JS try/catch.
            }
            engine.leftMs() // Also enforce the deadline if scheduling delayed the wake-up.
            ""
        }
        "base64Encode" -> Base64.getEncoder().encodeToString(input.toByteArray())
        "base64Decode" -> runCatching { String(Base64.getDecoder().decode(input)) }
            .getOrElse { throw jsError("base64Decode: not base64") }
        "md5" -> hex(MessageDigest.getInstance("MD5").digest(input.toByteArray()))
        "sha1" -> hex(MessageDigest.getInstance("SHA-1").digest(input.toByteArray()))
        "sha256" -> hex(MessageDigest.getInstance("SHA-256").digest(input.toByteArray()))
        "hmacSha256" -> {
            val key = input.substringBefore('\u0000')
            val text = input.substringAfter('\u0000')
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.toByteArray(), "HmacSHA256")) }
            hex(mac.doFinal(text.toByteArray()))
        }
        else -> throw jsError("unknown util $op")
    }

    @Serializable
    private data class Info(
        val id: String,
        val name: String,
        val version: String,
        val mirror: Boolean = false,
        val attest: Boolean = false,
        val lyricsCodecs: Boolean = false,
    )

    companion object {
        private const val MAX_PAGE_MESSAGE = 64 * 1024
        private const val MAX_LYRICS_CODEC_INPUT = 2 * 1024 * 1024
        private val CONTROLS = setOf("play", "pause", "next", "previous", "seek")
    }
}
