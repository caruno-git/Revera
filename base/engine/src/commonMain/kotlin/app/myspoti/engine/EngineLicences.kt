// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti.engine

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Widevine transport: the service certificate (fetched once: the Web Player asked for it three
 * times in one page load, always the same 702 bytes), the licence URL from melody (valid until
 * its `expires`, 24 h measured) and the licence POST itself. Challenge and licence are opaque CDM
 * messages; the core only carries them, with the headers the browser used (no content-type).
 */
internal class Licences(private val sp: SpClient, private val env: Environment, private val sdkVersion: String) {
    @Volatile private var certificate: ByteArray? = null
    @Volatile private var licenceUrl: String? = null
    @Volatile private var licenceUrlExpiresMs = 0L
    private val certLock = Mutex()
    private val urlLock = Mutex()
    var spclient: String = ""
    @Volatile var lastLicenceLatencyMs = 0L
        private set

    private val licenceChannel = object : LicenceChannel {
        override suspend fun serviceCertificate() = certificate()
        override suspend fun licence(challenge: ByteArray) = this@Licences.licence(challenge)
    }

    suspend fun certificate(): ByteArray {
        certificate?.let { return it }
        return certLock.withLock {
            certificate ?: sp.send(
                "GET", "${EngineConfig.SPCLIENT_WG}/widevine-license/v1/application-certificate", HeaderProfile.CLIENT_TOKEN,
            ).body.also { certificate = it }
        }
    }

    suspend fun licenceUrl(): String {
        licenceUrl?.takeIf { licenceUrlExpiresMs - 60_000 > env.nowMs() }?.let { return it }
        return urlLock.withLock {
            licenceUrl?.takeIf { licenceUrlExpiresMs - 60_000 > env.nowMs() }?.let { return@withLock it }
            val r = sp.send(
                "GET",
                "$spclient/melody/v1/license_url?keysystem=com.widevine.alpha&mediatype=audio&sdk_name=harmony&sdk_version=$sdkVersion",
                HeaderProfile.AUTH,
            )
            val l = EngineJson.decodeFromString(LicenseUrlResponse.serializer(), r.text())
            val url = if (l.uri.startsWith("http")) l.uri else "$spclient/${l.uri.trimStart('/')}"
            licenceUrlExpiresMs = if (l.expires > 0) l.expires * 1000 else env.nowMs() + 3_600_000
            licenceUrl = url
            url
        }
    }

    suspend fun licence(challenge: ByteArray): ByteArray {
        val url = licenceUrl()
        val t0 = env.nowMs()
        val r = sp.send("POST", url, HeaderProfile.AUTH, body = challenge)
        lastLicenceLatencyMs = env.nowMs() - t0
        return r.body
    }

    fun channel(): LicenceChannel = licenceChannel
}
