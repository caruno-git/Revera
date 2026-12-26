package app.myspoti.host.android

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GooglePlayServicesNotAvailableException
import okhttp3.Headers
import org.chromium.net.CronetEngine
import org.chromium.net.CronetException
import org.chromium.net.CronetProvider
import org.chromium.net.UploadDataProviders
import org.chromium.net.UrlRequest
import org.chromium.net.UrlResponseInfo
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Cronet from Google Play services: the Chromium network stack for a refused relayed command
 * on Android 13 and older, where the platform has no [PlatformStack] (see RelayRoutes).
 *
 * The provider Play services installs adds a few hundred KB to the APK. The embedded Cronet
 * (org.chromium.net:cronet-embedded) needs no Play services but ships about 10 MB of native code
 * for the two ABIs this app is built for; a phone without Play services keeps OkHttp and the
 * other address family only.
 *
 * The request carries the relay's headers less Accept-Encoding: Chromium writes its own, as
 * Chrome does, and decodes what it asked for. No cookie: the real Web Player sends none to
 * spclient.
 */
internal object CronetStack {
    @Volatile private var engine: CronetEngine? = null
    @Volatile private var started = false

    /** What the stack is: "ready (<provider> <version>)", "unavailable: <why>", "starting"... */
    @Volatile var status: String = "not started"
        private set

    val available: Boolean get() = engine != null

    /** This phone has no usable Google Play services, so [available] stays false until it has. */
    @Volatile var playServicesMissing = false
        private set

    /**
     * Whether [error], from the provider's install, says Google Play services are missing, turned
     * off or not Google's own. The same exception also reports a failure inside working ones.
     */
    internal fun saysNoPlayServices(error: Throwable?): Boolean =
        error is GooglePlayServicesNotAvailableException &&
            error.errorCode in setOf(ConnectionResult.SERVICE_MISSING, ConnectionResult.SERVICE_DISABLED, ConnectionResult.SERVICE_INVALID)

    private val executor by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "relay-cronet").apply { isDaemon = true } } }
    private val scheduler by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "relay-cronet-timeout").apply { isDaemon = true } } }

    private const val DEFAULT_TIMEOUT_MS = 20_000L
    private const val DEFAULT_MAX_BYTES = 8 * 1024 * 1024

    /** Installs the Play services provider in the background; [available] once it is there. */
    fun prepare(context: Context) {
        if (started || android.os.Build.VERSION.SDK_INT >= 34) return
        started = true
        status = "starting"
        val app = context.applicationContext
        runCatching {
            com.google.android.gms.net.CronetProviderInstaller.installProvider(app).addOnCompleteListener { task ->
                if (!task.isSuccessful) {
                    playServicesMissing = saysNoPlayServices(task.exception)
                    status = "unavailable: ${task.exception?.javaClass?.simpleName ?: "no Google Play services"}"
                    AppLog.d("relay: Cronet $status")
                    return@addOnCompleteListener
                }
                runCatching {
                    val provider = CronetProvider.getAllProviders(app)
                        .firstOrNull { it.isEnabled && it.name != CronetProvider.PROVIDER_NAME_FALLBACK }
                        ?: error("no native provider")
                    engine = provider.createBuilder().enableHttp2(true).enableQuic(true).enableBrotli(true).build()
                    status = "ready (${provider.name} ${provider.version})"
                }.onFailure { status = "unavailable: ${it.message}" }
                AppLog.d("relay: Cronet $status")
            }
        }.onFailure {
            status = "unavailable: ${it.message}"
            AppLog.d("relay: Cronet $status")
        }
    }

    fun fetch(
        url: String,
        method: String,
        headers: Headers,
        sent: String?,
        followRedirects: Boolean = true,
        allowRedirect: ((String) -> Boolean)? = null,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        maxBytes: Int = DEFAULT_MAX_BYTES,
        done: (code: Int, headers: List<Pair<String, String>>, text: String, protocol: String, error: String?) -> Unit,
    ) {
        val cronet = engine ?: return done(0, emptyList(), "", "", "Cronet $status")
        val out = ByteArrayOutputStream()
        val scratch = ByteArray(32 * 1024)
        val finished = AtomicBoolean(false)
        val activeRequest = AtomicReference<UrlRequest?>(null)
        val timeout = scheduler.schedule({
            if (finished.compareAndSet(false, true)) {
                runCatching { activeRequest.get()?.cancel() }
                done(0, emptyList(), "", "", "timeout")
            }
        }, timeoutMs, TimeUnit.MILLISECONDS)

        fun finish(code: Int, responseHeaders: List<Pair<String, String>>, text: String, protocol: String, error: String?) {
            timeout.cancel(false)
            if (finished.compareAndSet(false, true)) done(code, responseHeaders, text, protocol, error)
        }

        val callback = object : UrlRequest.Callback() {
            override fun onRedirectReceived(request: UrlRequest, info: UrlResponseInfo, newLocationUrl: String) {
                if (!followRedirects) {
                    finish(info.httpStatusCode, info.allHeadersAsList.map { it.key to it.value }, "", info.negotiatedProtocol, null)
                    request.cancel()
                    return
                }
                if (allowRedirect != null && !allowRedirect(newLocationUrl)) {
                    finish(0, emptyList(), "", "", "redirect blocked")
                    request.cancel()
                    return
                }
                request.followRedirect()
            }

            override fun onResponseStarted(request: UrlRequest, info: UrlResponseInfo) = request.read(ByteBuffer.allocateDirect(32 * 1024))

            override fun onReadCompleted(request: UrlRequest, info: UrlResponseInfo, buffer: ByteBuffer) {
                buffer.flip()
                val n = buffer.remaining()
                if (out.size() + n > maxBytes) {
                    finish(0, emptyList(), "", "", "response too large")
                    request.cancel()
                    return
                }
                buffer.get(scratch, 0, n)
                out.write(scratch, 0, n)
                buffer.clear()
                request.read(buffer)
            }

            override fun onSucceeded(request: UrlRequest, info: UrlResponseInfo) =
                finish(info.httpStatusCode, info.allHeadersAsList.map { it.key to it.value }, out.toString(Charsets.UTF_8.name()), info.negotiatedProtocol, null)

            override fun onFailed(request: UrlRequest, info: UrlResponseInfo?, error: CronetException) =
                finish(0, emptyList(), "", "", error.message ?: "failed")

            override fun onCanceled(request: UrlRequest, info: UrlResponseInfo?) = finish(0, emptyList(), "", "", "canceled")
        }
        runCatching {
            val builder = cronet.newUrlRequestBuilder(url, callback, executor).setHttpMethod(method)
            headers.forEach { (name, value) -> if (!name.equals("Accept-Encoding", true)) builder.addHeader(name, value) }
            if (method != "GET" && method != "HEAD") {
                // Cronet refuses a body without a type: the one a browser's fetch gives a string body.
                if (headers["Content-Type"] == null) builder.addHeader("Content-Type", "text/plain;charset=UTF-8")
                builder.setUploadDataProvider(UploadDataProviders.create((sent ?: "").toByteArray()), executor)
            }
            val req = builder.build()
            activeRequest.set(req)
            if (!finished.get()) req.start()
        }.onFailure { finish(0, emptyList(), "", "", it.message ?: "not sent") }
    }
}
