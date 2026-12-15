package app.myspoti.engine.android

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import org.mozilla.gecko.GeckoNetworkManager
import org.mozilla.gecko.GeckoThread
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoWebExecutor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Process-wide singleton for Mozilla's [GeckoRuntime] (Gecko engine + Necko network stack).
 * GeckoView enforces at most one [GeckoRuntime] per Android process, created on the main thread.
 */
object GeckoRuntimeHolder {
    private val lock = Any()
    @Volatile private var instance: GeckoRuntime? = null
    @Volatile private var webExecutor: GeckoWebExecutor? = null

    fun runtime(context: Context): GeckoRuntime {
        instance?.let { return it }
        synchronized(lock) {
            instance?.let { return it }
            val app = context.applicationContext
            val debuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            val cfgFile = java.io.File(app.filesDir, "gecko-necko-config.yaml")
            runCatching {
                cfgFile.writeText(
                    """
                    prefs:
                      network.http.http3.enable: false
                      network.dns.disableIPv6: true
                      network.trr.mode: 5
                      security.tls.enable_kyber: false
                      security.tls.enable_0rtt_data: false
                      network.dns.cacheEntries: 800
                      network.dns.cacheExpiration: 3600
                      network.http.keep-alive.timeout: 115
                      network.http.max-persistent-connections-per-server: 12
                      network.http.speculative-parallel-limit: 12
                      network.http.http2.coalescing-enabled: false
                      network.http.http2.ping-threshold: 15
                      network.http.http2.ping-timeout: 5
                      network.http.response.timeout: 15
                    """.trimIndent() + "\n",
                )
            }
            val builder = GeckoRuntimeSettings.Builder()
                .consoleOutput(debuggable)
                .remoteDebuggingEnabled(debuggable)
                .aboutConfigEnabled(debuggable)
            if (cfgFile.isFile) builder.configFilePath(cfgFile.absolutePath)
            val settings = builder.build()
            val rt = if (Looper.myLooper() == Looper.getMainLooper()) {
                GeckoRuntime.create(app, settings).also { keepNeckoAliveInBackground(app) }
            } else {
                var created: GeckoRuntime? = null
                var err: Throwable? = null
                val latch = CountDownLatch(1)
                Handler(Looper.getMainLooper()).post {
                    try {
                        created = GeckoRuntime.create(app, settings).also { keepNeckoAliveInBackground(app) }
                    } catch (t: Throwable) {
                        err = t
                    } finally {
                        latch.countDown()
                    }
                }
                if (!latch.await(15, TimeUnit.SECONDS)) {
                    throw IllegalStateException("Timed out creating GeckoRuntime on main thread")
                }
                err?.let { throw it }
                created ?: throw IllegalStateException("GeckoRuntime.create returned null")
            }
            instance = rt
            return rt
        }
    }

    /**
     * GeckoRuntime registers a ProcessLifecycleOwner observer that calls
     * `GeckoNetworkManager.stop()` + `GeckoThread.onPause()` 700ms after the last Activity
     * pauses/stops (screen lock or switching apps). For a music player, that freezes Necko HTTP
     * requests (`POST melody`, `PUT state`, `storage-resolve`, `seektables`) at the end of a track.
     *
     * Listen to ActivityLifecycleCallbacks and resume GeckoThread + GeckoNetworkManager right
     * after ProcessLifecycleOwner's 700ms timeout, and also expose [ensureAwake] for [NeckoHttp].
     */
    private fun keepNeckoAliveInBackground(app: Context) {
        val application = app.applicationContext as? Application ?: return
        val main = Handler(Looper.getMainLooper())
        val wake = Runnable { ensureAwake(app) }
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPaused(activity: Activity) {
                main.postDelayed(wake, 150L)
                main.postDelayed(wake, 850L)
            }

            override fun onActivityStopped(activity: Activity) {
                main.postDelayed(wake, 150L)
                main.postDelayed(wake, 850L)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    @Volatile private var lastNetResetAt: Long = 0L

    /** Ensures GeckoThread and GeckoNetworkManager are running (safe/idempotent on main thread). */
    fun ensureAwake(context: Context) {
        val app = context.applicationContext
        runCatching { GeckoThread.onResume() }
        runCatching { GeckoNetworkManager.getInstance().start(app) }
    }

    /**
     * Forces Necko to flush dead/half-open TCP/HTTP2 sockets after a carrier/VPN drop by
     * cycling GeckoNetworkManager (triggers Gecko's `network:link-status-changed`).
     * Rate-limited to at most once every 5 seconds.
     */
    fun resetNetwork(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastNetResetAt < 10_000L) return
        lastNetResetAt = now
        val app = context.applicationContext
        runCatching { GeckoThread.onResume() }
        runCatching { GeckoNetworkManager.getInstance().stop() }
        runCatching { GeckoNetworkManager.getInstance().start(app) }
    }

    /** Shared Mozilla Necko HTTP/2 + HTTP/3 + QUIC executor backed by [runtime]. */
    fun executor(context: Context): GeckoWebExecutor {
        webExecutor?.let { return it }
        synchronized(lock) {
            webExecutor?.let { return it }
            val exec = GeckoWebExecutor(runtime(context))
            webExecutor = exec
            return exec
        }
    }
}
