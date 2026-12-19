package app.myspoti.host.android

import java.net.URI
import java.security.MessageDigest

/** Only internal namespace keys are persisted; context ids are opaque and never reused after retirement. */
object GeckoScopePolicy {
    fun key(namespace: String, owner: String): String {
        require(namespace in setOf("spotify", "extension-auth"))
        require(owner.isNotBlank())
        val digest = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return "$namespace-$digest"
    }
    fun webUrl(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.rawUserInfo == null
    }.getOrDefault(false)
}
