package app.myspoti.engine.android

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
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
                      network.http.max-persistent-connections-per-server: 12
                      network.http.speculative-parallel-limit: 12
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
                GeckoRuntime.create(app, settings)
            } else {
                var created: GeckoRuntime? = null
                var err: Throwable? = null
                val latch = CountDownLatch(1)
                Handler(Looper.getMainLooper()).post {
                    try {
                        created = GeckoRuntime.create(app, settings)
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
