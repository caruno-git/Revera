package app.revera.desktop.contracts

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class DesktopAccessKeyConfig(
    val pandaService: String = "",
    val pandaBaseUrl: String = "",
    val pandaGetKeyBaseUrl: String = "",
    val cutyApiToken: String = "",
    val cutyQuickLinkBase: String = "",
    val getKeyUrl: String = "",
    val required: Boolean = false,
    // Backward-compatible aliases kept for existing callers and UI tests.
    val serverUrl: String = "",
    val publicKeyB64: String = "",
    val yotoLinkUrl: String = "",
) {
    val normalizedPandaService: String
        get() = pandaService.trim()

    val normalizedPandaBaseUrl: String
        get() = pandaBaseUrl.trim()
            .ifBlank { serverUrl.trim() }
            .ifBlank { DEFAULT_PANDA_BASE_URL }
            .trimEnd('/')

    val normalizedPandaGetKeyBaseUrl: String
        get() = pandaGetKeyBaseUrl.trim()
            .ifBlank { DEFAULT_PANDA_GET_KEY_BASE_URL }
            .trimEnd('/')

    val normalizedCutyApiToken: String
        get() = cutyApiToken.trim()

    val normalizedCutyQuickLinkBase: String
        get() = cutyQuickLinkBase.trim()
            .ifBlank { DEFAULT_CUTY_QUICK_LINK_BASE }
            .trimEnd('/')

    val normalizedGetKeyUrl: String
        get() = getKeyUrl.trim().ifBlank { yotoLinkUrl.trim() }

    val normalizedServerUrl: String
        get() = normalizedPandaBaseUrl

    val isConfigured: Boolean
        get() = normalizedPandaService.isNotBlank() && normalizedPandaBaseUrl.isNotBlank()

    fun hasGetKeyDestination(): Boolean =
        normalizedGetKeyUrl.isNotBlank() || normalizedPandaService.isNotBlank()

    fun buildDirectGetKeyUrl(deviceId: String): String? {
        val hwid = deviceId.trim()
        val service = normalizedPandaService
        val customUrl = normalizedGetKeyUrl
        if (customUrl.isNotBlank()) {
            return customUrl
                .replace("{service}", encodeUrlComponent(service))
                .replace("{hwid}", encodeUrlComponent(hwid))
        }
        if (service.isBlank()) return null
        val base = normalizedPandaGetKeyBaseUrl
        val encodedService = encodeUrlComponent(service)
        val encodedHwid = encodeUrlComponent(hwid)
        return when {
            base.contains("{service}") || base.contains("{hwid}") -> base
                .replace("{service}", encodedService)
                .replace("{hwid}", encodedHwid)
            base.contains("?") -> "$base&service=$encodedService&hwid=$encodedHwid"
            else -> "$base/$encodedService?hwid=$encodedHwid"
        }
    }

    companion object {
        const val DEFAULT_PANDA_BASE_URL = "https://api.pandauth.com"
        const val DEFAULT_PANDA_GET_KEY_BASE_URL = "https://ads.pandauth.com/getkey"
        const val DEFAULT_CUTY_QUICK_LINK_BASE = "https://api.cuty.io/quick"

        private fun encodeUrlComponent(raw: String): String =
            URLEncoder.encode(raw, StandardCharsets.UTF_8).replace("+", "%20")
    }
}

@Serializable
data class DesktopKeyLease(
    val version: Int = CURRENT_VERSION,
    val keyId: String,
    val deviceId: String,
    val serviceId: String = "",
    val premium: Boolean = false,
    val keyless: Boolean = false,
    val lifetime: Boolean = false,
    val note: String = "",
    val telegramUserId: String = "",
    val issuedAt: Long,
    val activatedAt: Long,
    val expiresAt: Long,
    val lastVerifiedAt: Long = 0L,
    val serverTime: Long = 0L,
    val publicKey: String = "",
    val signature: String = "",
) {
    companion object {
        const val CURRENT_VERSION = 2
    }
}

enum class DesktopKeyLockReason {
    NO_KEY,
    INVALID_KEY,
    EXPIRED,
    REVOKED,
    BOUND_OTHER_DEVICE,
    TAMPERED,
    RATE_LIMITED,
    NETWORK_ERROR,
    SERVER_UNCONFIGURED,
}

sealed interface DesktopAccessKeyState {
    data object NotRequired : DesktopAccessKeyState

    data object Checking : DesktopAccessKeyState

    data class Locked(
        val reason: DesktopKeyLockReason,
        val message: String? = null,
    ) : DesktopAccessKeyState

    data class Active(
        val lease: DesktopKeyLease,
        val offlineGrace: Boolean = false,
    ) : DesktopAccessKeyState
}

sealed interface DesktopKeyActivationResult {
    data class Activated(val lease: DesktopKeyLease) : DesktopKeyActivationResult

    data class Failed(
        val reason: DesktopKeyLockReason,
        val message: String,
    ) : DesktopKeyActivationResult
}

interface DesktopAccessKeyService {
    val config: DesktopAccessKeyConfig
    val deviceId: String
    val state: StateFlow<DesktopAccessKeyState>

    suspend fun initialize()

    suspend fun activate(key: String): DesktopKeyActivationResult

    suspend fun verifyNow(): DesktopAccessKeyState

    suspend fun clearKey()

    fun checkLocalExpiry(): DesktopAccessKeyState = state.value

    fun buildDirectGetKeyUrl(): String? = config.buildDirectGetKeyUrl(deviceId)

    suspend fun resolveGetKeyUrl(): String? = buildDirectGetKeyUrl()
}

object DisabledDesktopAccessKeyService : DesktopAccessKeyService {
    override val config: DesktopAccessKeyConfig = DesktopAccessKeyConfig()
    override val deviceId: String = "disabled"
    override val state: StateFlow<DesktopAccessKeyState> = MutableStateFlow(DesktopAccessKeyState.NotRequired)

    override suspend fun initialize() = Unit

    override suspend fun activate(key: String): DesktopKeyActivationResult =
        DesktopKeyActivationResult.Failed(DesktopKeyLockReason.SERVER_UNCONFIGURED, "Key service is disabled.")

    override suspend fun verifyNow(): DesktopAccessKeyState = DesktopAccessKeyState.NotRequired

    override suspend fun clearKey() = Unit
}
