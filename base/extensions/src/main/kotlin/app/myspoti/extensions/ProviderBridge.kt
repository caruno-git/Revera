package app.myspoti.extensions

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable

/**
 * Declarative descriptor for a music-service provider extension (`manifest.json` `"provider"`).
 * Any extension (built-in or third-party) declaring this block gets an isolated WebView session,
 * an optional sign-in dialog, authenticated `myspoti.provider.http` requests (cookies injected
 * host-side, never exposed to JS), and automatic registration in Onboarding, Home, Search, Library,
 * and Catalog.
 */
@Serializable
data class ProviderSpec(
    /** Short URI/account scheme key: `"ytmusic"`, `"soundcloud"`, `"yandex"`. Never `"spotify"` or `"none"`. */
    val key: String,
    /** HTTPS origin of the service (used for cookie lookup, WebView profile isolation, and Origin headers). */
    val origin: String,
    /** Optional HTTPS sign-in URL opened in the generic WebView sign-in dialog. */
    val signInUrl: String? = null,
    /** HTTPS URLs whose cookies belong to this provider's session profile (cleared on sign-out). */
    val sessionUrls: List<String> = emptyList(),
    /** Cookie name whose presence indicates a signed-in session (e.g. `"SAPISID"`). */
    val authCookie: String? = null,
    /** Optional fallback cookie name (e.g. `"__Secure-3PAPISID"`). */
    val fallbackAuthCookie: String? = null,
    /** How the host attaches auth to `myspoti.provider.http` requests: `"cookie"`, `"sapisidhash"`, or `"none"`. */
    val authScheme: String = "cookie",
) {
    fun problems(): List<String> = buildList {
        if (!KEY.matches(key) || key == "spotify" || key == "none") {
            add("provider.key \"$key\": 2-24 lowercase letters, digits, _ or - (not spotify/none)")
        }
        if (!isHttpsOrigin(origin)) add("provider.origin \"$origin\": must be an https:// origin")
        signInUrl?.let { if (!isHttpsUrl(it)) add("provider.signInUrl: must be an https:// URL") }
        sessionUrls.forEach { if (!isHttpsUrl(it)) add("provider.sessionUrls \"$it\": must be an https:// URL") }
        if (sessionUrls.size > 16) add("provider.sessionUrls: 16 URLs at most")
        if (authScheme !in AUTH_SCHEMES) add("provider.authScheme \"$authScheme\": must be one of ${AUTH_SCHEMES.joinToString()}")
    }

    private fun isHttpsUrl(url: String): Boolean =
        runCatching { java.net.URI(url).let { it.scheme == "https" && !it.host.isNullOrBlank() } }.getOrDefault(false)

    private fun isHttpsOrigin(url: String): Boolean =
        runCatching { java.net.URI(url).let { it.scheme == "https" && !it.host.isNullOrBlank() && (it.path.isNullOrEmpty() || it.path == "/") } }.getOrDefault(false)

    companion object {
        private val KEY = Regex("[a-z0-9][a-z0-9_-]{1,23}")
        val AUTH_SCHEMES = setOf("cookie", "sapisidhash", "none")
    }
}

/**
 * Runtime helpers for the generic `provider.api` bridge (`myspoti.provider.*`).
 * Enforces the extension's own `network` host allowlist and rate limits before delegating to the host.
 */
internal object ProviderBridge {
    private const val MAX_PROVIDER_ANSWER = 8 * 1024 * 1024
    private const val MAX_PROVIDER_CALLS_PER_MINUTE = 240

    fun http(
        id: String,
        host: Host,
        requestJson: String,
        refusal: (HttpRequest) -> String?,
        leftMs: () -> Long,
        remainingMs: () -> Int,
        throttle: (ArrayDeque<Long>, Int, String) -> Unit,
        times: ArrayDeque<Long>,
        timeLimit: () -> Throwable,
        wrapError: (String) -> RuntimeException,
    ): String {
        if (!host.supportsProviderBridge) throw wrapError("provider.http: unavailable on this host")
        val req = runCatching { ExtJson.decodeFromString(HttpRequest.serializer(), requestJson) }
            .getOrElse { throw wrapError("provider.http: unreadable request") }
        refusal(req)?.let { throw wrapError(it.replaceFirst("http:", "provider.http:")) }
        throttle(times, MAX_PROVIDER_CALLS_PER_MINUTE, "provider calls")
        val bounded = req.copy(timeout = req.timeout.coerceAtMost(remainingMs()))
        val response = try {
            runBlocking { withTimeout(leftMs()) { host.providerHttp(id, bounded) } }
        } catch (e: TimeoutCancellationException) {
            throw timeLimit()
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            throw wrapError("provider.http: ${e.message ?: e.javaClass.simpleName}")
        }
        val encoded = ExtJson.encodeToString(HttpResponse.serializer(), response)
        if (encoded.length > MAX_PROVIDER_ANSWER) throw wrapError("provider.http: answer too large")
        return encoded
    }

    fun session(id: String, host: Host, wrapError: (String) -> RuntimeException): String {
        if (!host.supportsProviderBridge) throw wrapError("provider.session: unavailable on this host")
        return try {
            host.providerSession(id)
        } catch (e: Exception) {
            throw wrapError("provider.session: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun action(id: String, host: Host, op: String, arg: String?, wrapError: (String) -> RuntimeException): String {
        if (!host.supportsProviderBridge) throw wrapError("provider.action: unavailable on this host")
        if (op.isBlank() || op.length > 64) throw wrapError("provider.action: invalid op")
        return try {
            host.providerAction(id, op, arg)
        } catch (e: Exception) {
            throw wrapError("provider.action($op): ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
