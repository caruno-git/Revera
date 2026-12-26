package app.revera.desktop.contracts

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

data class DesktopAccessKeyConfig(
    val serverUrl: String = "",
    val publicKeyB64: String = "",
    val yotoLinkUrl: String = "",
    val required: Boolean = false,
) {
    val normalizedServerUrl: String
        get() = serverUrl.trim().trimEnd('/')

    val isConfigured: Boolean
        get() = normalizedServerUrl.isNotBlank() && publicKeyB64.trim().isNotBlank()
}

@Serializable
data class DesktopKeyLease(
    val version: Int = 1,
    val keyId: String,
    val deviceId: String,
    val telegramUserId: String = "",
    val issuedAt: Long,
    val activatedAt: Long,
    val expiresAt: Long,
    val serverTime: Long = 0L,
    val publicKey: String = "",
    val signature: String,
)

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
