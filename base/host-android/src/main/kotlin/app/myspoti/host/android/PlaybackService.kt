package app.myspoti.host.android

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.session.MediaSessionCompat
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media.MediaBrowserServiceCompat
import androidx.media.session.MediaButtonReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Media session + notification + browser service. The app pushes the state with [update]
 * and receives commands through [controls]; the service never talks to Spotify itself.
 */
class PlaybackService : MediaBrowserServiceCompat() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var session: MediaSessionCompat
    private lateinit var covers: PlaybackCoverLoader
    private lateinit var presenter: PlaybackSessionPresenter
    private lateinit var router: PlaybackCommandRouter
    private lateinit var locks: PlaybackLockController

    override fun onCreate() {
        super.onCreate()
        instance = this
        covers = PlaybackCoverLoader(this, scope) { http }
        locks = PlaybackLockController(this, handler) { current }
        router = PlaybackCommandRouter(this, { controls }, { current }, ::ensureStarted)
        session = MediaSessionCompat(this, "Myspoti").apply {
            setCallback(router.createSessionCallback())
        }
        presenter = PlaybackSessionPresenter(this, session, covers)
        presenter.initializeSession()
        sessionToken = session.sessionToken
        presenter.createChannel()
        published = current
        publishedAt = SystemClock.elapsedRealtime()
        current?.let { apply(it) }
        applyQueue()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val info = current
        locks.startForegroundSafely(presenter.buildNotification(info), always = true)
        if (intent?.action == PlaybackSessionPresenter.INTENT_ACTION_LIKE) {
            router.command("like", wake = false) { setLiked(!(current?.liked ?: false)) }
        } else {
            MediaButtonReceiver.handleIntent(session, intent)
        }
        if (info != null) show(info)
        if (info?.playing != true && router.isStopIntent(intent)) {
            locks.stopAfterMediaDismiss()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        instance = null
        locks.releaseLocks()
        covers.cancel()
        session.release()
        scope.cancel()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (locks.playingRemote || keepsPlayingOnClose(this)) {
            if (current?.makesSound != true) stopSelf()
            return
        }
        val sounding = current?.makesSound == true
        if (current != null) controls?.pause()
        if (!sounding) {
            stopSelf()
            return
        }
        locks.scheduleCloseStop(CLOSE_STOP_MS)
    }

    private fun ensureStarted() {
        if (locks.foreground) return
        runCatching { ContextCompat.startForegroundService(this, Intent(this, PlaybackService::class.java)) }
            .onFailure { AppLog.d("service not started from a car command: ${it.javaClass.simpleName} ${it.message?.take(80)}") }
    }

    private fun onCoverLoaded() {
        current?.let {
            apply(it)
            show(it)
        }
    }

    private fun apply(raw: NowPlayingInfo) {
        presenter.applyMetadataAndState(raw, queue, activeQueueId, ::onCoverLoaded)
    }

    private fun applyPlaybackState(info: NowPlayingInfo) {
        presenter.applyPlaybackState(info, queue, activeQueueId)
    }

    private fun applyQueue() {
        presenter.applyQueue(queueTitle, queue, activeQueueId, current)
    }

    private fun show(info: NowPlayingInfo) {
        val notification = presenter.buildNotificationIfChanged(info, locks.foreground, ::onCoverLoaded)
        locks.applyNotificationState(info, notification)
    }

    private fun setRemote(remote: Boolean, volume: Int) {
        val changed = remote != locks.playingRemote
        locks.playingRemote = remote
        if (changed) locks.updateLocks(current)
        presenter.setPlaybackRouting(remote, volume) { v -> controls?.setRemoteVolume(v) }
    }

    // Media browser (Android Auto).
    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? {
        val packages = runCatching { packageManager.getPackagesForUid(clientUid)?.toList() }.getOrNull().orEmpty()
        if (clientPackageName != packageName && clientPackageName !in packages) return null
        if (clientPackageName != packageName) {
            AppLog.d("media browser connected: $clientPackageName (browse: ${if (mayBrowse(clientPackageName)) "yes" else "no"})")
        }
        if (!mayBrowse(clientPackageName)) {
            Log.w("Myspoti", "media browser: empty root for $clientPackageName")
            return BrowserRoot(PlaybackCommandRouter.EMPTY_ROOT_ID, null)
        }
        router.command("prepare", wake = false) { prepare() }
        return router.buildBrowserRoot(rootHints)
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowserCompat.MediaItem>>) {
        if (parentId == PlaybackCommandRouter.EMPTY_ROOT_ID || !callerMayBrowse()) return result.sendResult(mutableListOf())
        if (parentId == PlaybackCommandRouter.RECENT_ROOT_ID) return result.sendResult(router.recentItems())
        val lib = library ?: return result.sendResult(mutableListOf())
        result.detach()
        scope.launch {
            val outcome = runCatching { lib.children(this@PlaybackService, parentId).toMutableList() }
            val items = outcome.getOrNull()
            if (items == null) Log.w("Myspoti", "browse $parentId: ${outcome.exceptionOrNull()?.message}")
            result.sendResult(items ?: mutableListOf())
        }
    }

    override fun onSearch(query: String, extras: Bundle?, result: Result<MutableList<MediaBrowserCompat.MediaItem>>) {
        if (!callerMayBrowse()) return result.sendResult(mutableListOf())
        val lib = library ?: return result.sendResult(mutableListOf())
        result.detach()
        scope.launch {
            val outcome = runCatching { lib.search(query).toMutableList() }
            val items = outcome.getOrNull()
            if (items == null) Log.w("Myspoti", "search: ${outcome.exceptionOrNull()?.message}")
            result.sendResult(items ?: mutableListOf())
        }
    }

    private fun mayBrowse(clientPackageName: String): Boolean {
        if (clientPackageName == packageName || clientPackageName in PlaybackCommandRouter.ALLOWED_BROWSERS) return true
        if (clientPackageName in PlaybackCommandRouter.STORE_BROWSERS) return installedFromPlay(clientPackageName)
        val flags = runCatching { packageManager.getApplicationInfo(clientPackageName, 0).flags }.getOrDefault(0)
        return (flags and ApplicationInfo.FLAG_SYSTEM) != 0
    }

    private fun installedFromPlay(pkg: String): Boolean = runCatching {
        val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) packageManager.getInstallSourceInfo(pkg).installingPackageName
        else @Suppress("DEPRECATION") packageManager.getInstallerPackageName(pkg)
        installer == PlaybackCommandRouter.PLAY_STORE
    }.getOrDefault(false)

    private fun callerMayBrowse(): Boolean {
        val caller = runCatching { currentBrowserInfo }.getOrNull() ?: return false
        val packages = runCatching { packageManager.getPackagesForUid(caller.uid)?.toList() }.getOrNull().orEmpty()
        return caller.packageName in packages && mayBrowse(caller.packageName)
    }

    companion object {
        private const val CLOSE_STOP_MS = 800L
        private const val CLOSE_PREFS = "playback_service"
        private const val KEEP_PLAYING_KEY = "keep_playing_on_close"
        private const val SKIP_KEY = "headset_skips_on_episodes"

        /** The music goes on when the app is closed from the recent apps (off: it stops). */
        fun keepsPlayingOnClose(context: Context): Boolean =
            context.getSharedPreferences(CLOSE_PREFS, Context.MODE_PRIVATE).getBoolean(KEEP_PLAYING_KEY, false)

        fun setKeepsPlayingOnClose(context: Context, on: Boolean) =
            context.getSharedPreferences(CLOSE_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEEP_PLAYING_KEY, on).apply()

        /** Earbud next / previous skip 15 s on a podcast episode (default); off: next / previous episode. */
        fun skipsOnEpisodes(context: Context): Boolean =
            context.getSharedPreferences(CLOSE_PREFS, Context.MODE_PRIVATE).getBoolean(SKIP_KEY, true)

        fun setSkipsOnEpisodes(context: Context, on: Boolean) =
            context.getSharedPreferences(CLOSE_PREFS, Context.MODE_PRIVATE).edit().putBoolean(SKIP_KEY, on).apply()

        const val ROOT_ID = "root"

        private val http: OkHttpClient by lazy { MyspotiRuntime.apiHttp.newBuilder().build() }

        @Volatile private var instance: PlaybackService? = null
        @Volatile private var current: NowPlayingInfo? = null
        @Volatile private var queue: List<QueueEntry> = emptyList()
        @Volatile private var queueTitle: String? = null
        @Volatile private var activeQueueId = MediaSessionCompat.QueueItem.UNKNOWN_ID.toLong()
        @Volatile private var published: NowPlayingInfo? = null
        @Volatile private var publishedAt = 0L

        /** Set once by the app. */
        @Volatile var controls: PlaybackControls? = null
        @Volatile var library: MediaLibrary? = null

        /** True while the service runs (its notification is up): the app may be in the background. */
        val isRunning: Boolean get() = instance != null

        /** A pause was asked on purpose (not the gap between two songs): the locks go at once. */
        fun pausedOnPurpose() {
            val svc = instance ?: return
            svc.handler.post { svc.locks.markPausedOnPurpose() }
        }

        /** What the service holds, for the screen off / on lines of the diagnostic ([ScreenWatch]). */
        internal fun statusLine(): String {
            val svc = instance
            val c = current
            val locksSummary = svc?.locks?.statusSummary() ?: "service none, cpu lock held=null, wifi lock held=null"
            return "$locksSummary, playing=${c?.playing} buffering=${c?.buffering}"
        }

        /** The position the notification was last given. */
        internal fun statusTrack(): String? = current?.id

        internal fun statusPosition(): Long {
            val c = current ?: return 0L
            val p = published?.takeIf { it.id == c.id && it.sameAs(c) } ?: return c.positionMs
            val elapsed = (SystemClock.elapsedRealtime() - publishedAt).coerceAtLeast(0L)
            val estimate = p.positionMs + if (p.playing && !p.buffering) (elapsed * p.speed).toLong() else 0L
            return if (p.durationMs > 0) estimate.coerceIn(0L, p.durationMs) else estimate.coerceAtLeast(0L)
        }

        /** Starts the service ahead of a play that is about to make sound. */
        fun ensureStarted(context: Context) {
            if (instance != null) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java)) }
                .onFailure { AppLog.d("service not started for playback: ${it.javaClass.simpleName} ${it.message?.take(80)}") }
        }

        /** Pushes the now-playing state; starts the service when playback starts. */
        fun update(context: Context, info: NowPlayingInfo) {
            current = info
            val svc = instance
            if (svc == null) {
                if (info.makesSound) {
                    runCatching { ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java)) }
                        .onFailure { AppLog.d("service not started for playback: ${it.javaClass.simpleName} ${it.message?.take(80)}") }
                }
                return
            }
            val now = SystemClock.elapsedRealtime()
            val shown = published
            if (shown != null && shown.sameAs(info)) {
                if (!info.positionJumpedFrom(shown, now - publishedAt)) return
                published = info
                publishedAt = now
                svc.applyPlaybackState(info)
                svc.locks.updateLocks(info)
                return
            }
            published = info
            publishedAt = now
            svc.apply(info)
            svc.show(info)
            if (info.makesSound && !svc.locks.foreground) svc.ensureStarted()
        }

        /** Pushes the queue the car shows: [items] in order, [activeId] the row now playing (none: null). */
        fun updateQueue(title: String?, items: List<QueueEntry>, activeId: Long?) {
            val active = activeId ?: MediaSessionCompat.QueueItem.UNKNOWN_ID.toLong()
            if (title == queueTitle && items == queue && active == activeQueueId) return
            queue = items
            queueTitle = title
            activeQueueId = active
            instance?.applyQueue()
        }

        /** Signed out: the notification and the media session go, nothing of the account stays. */
        fun end() {
            current = null
            published = null
            queue = emptyList()
            queueTitle = null
            activeQueueId = MediaSessionCompat.QueueItem.UNKNOWN_ID.toLong()
            instance?.let { svc ->
                svc.applyQueue()
                svc.locks.stopForSignOut()
                svc.session.isActive = false
                svc.stopSelf()
            }
        }

        /** [remote] when a Connect device plays; [volume] 0..100. */
        fun setPlaybackDevice(remote: Boolean, volume: Int) {
            instance?.setRemote(remote, volume)
        }

        /** Covers a background network fetch ahead with the Wi-Fi lock. Any thread. */
        fun noteNetworkLoad() {
            val svc = instance ?: return
            svc.handler.post { svc.locks.noteNetworkLoad() }
        }
    }
}
