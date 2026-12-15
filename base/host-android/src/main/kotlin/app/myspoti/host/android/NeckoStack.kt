package app.myspoti.host.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.myspoti.engine.android.GeckoRuntimeHolder
import okhttp3.Headers
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/**
 * Mozilla Necko network stack for relayed control commands ([ControlRelay]), replacing Cronet
 * with GeckoView's [GeckoWebExecutor].
 */
internal object NeckoStack {
    @Volatile private var executor: GeckoWebExecutor? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var started = false

    @Volatile var status: String = "not started"
        private set

    val available: Boolean get() = executor != null

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "relay-necko").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    fun prepare(context: Context) {
        if (started) return
        started = true
        status = "starting"
        val app = context.applicationContext
        appContext = app
        io.execute {
            runCatching {
                executor = GeckoRuntimeHolder.executor(app)
                status = "ready (Necko)"
            }.onFailure {
                status = "unavailable: ${it.message ?: it.javaClass.simpleName}"
            }
            AppLog.d("relay: Necko $status")
        }
    }

    fun fetch(
        url: String,
        method: String,
        headers: Headers,
        sent: String?,
        done: (code: Int, headers: List<Pair<String, String>>, text: String, protocol: String, error: String?) -> Unit,
    ) {
        val exec = executor ?: return done(0, emptyList(), "", "", "Necko $status")
        runCatching {
            val builder = WebRequest.Builder(url)
                .method(method)
                .cacheMode(WebRequest.CACHE_MODE_NO_STORE)
            for (i in 0 until headers.size) {
                val k = headers.name(i)
                if (!k.equals("accept-encoding", true)) builder.addHeader(k, headers.value(i))
            }
            if (sent != null) {
                val bytes = sent.toByteArray(Charsets.UTF_8)
                val buf = ByteBuffer.allocateDirect(bytes.size)
                buf.put(bytes)
                buf.flip()
                builder.body(buf)
                if (headers["Content-Type"] == null) builder.addHeader("content-type", "application/json")
            }
            val req = builder.build()
            main.post {
                runCatching {
                    appContext?.let { GeckoRuntimeHolder.ensureAwake(it) }
                    exec.fetch(req, GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS).accept(
                        { resp ->
                            if (resp == null) {
                                done(0, emptyList(), "", "necko", "null response")
                                return@accept
                            }
                            io.execute {
                                runCatching {
                                    val text = resp.body?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                                    val list = resp.headers.entries.map { it.key to it.value }
                                    done(resp.statusCode, list, text, "necko", null)
                                }.onFailure { e ->
                                    done(0, emptyList(), "", "necko", e.message ?: "read failed")
                                }
                            }
                        },
                        { err ->
                            done(0, emptyList(), "", "necko", err?.message ?: "Necko fetch failed")
                        },
                    )
                }.onFailure {
                    done(0, emptyList(), "", "necko", it.message ?: "not sent")
                }
            }
        }.onFailure {
            done(0, emptyList(), "", "necko", it.message ?: "not sent")
        }
    }
}
