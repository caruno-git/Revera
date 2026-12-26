package app.revera.desktop.keys

import app.revera.desktop.contracts.DesktopAccessKeyConfig
import app.revera.desktop.contracts.DesktopAccessKeyService
import app.revera.desktop.contracts.DesktopAccessKeyState
import app.revera.desktop.contracts.DesktopKeyActivationResult
import app.revera.desktop.contracts.DesktopKeyLease
import app.revera.desktop.contracts.DesktopKeyLockReason
import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPaths
import app.revera.desktop.os.AtomicFileStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.UUID

class DesktopAccessKeyManager(
    private val paths: DesktopPaths,
    override val config: DesktopAccessKeyConfig,
    httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val offlineGraceMs: Long = DesktopKeyLeaseVerifier.DEFAULT_OFFLINE_GRACE_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : DesktopAccessKeyService {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val pandaClient = DesktopPandaAuthClient(httpClient, clock)
    private val cutyShortener = DesktopCutyLinkShortener(httpClient, logger)

    private val deviceIdFile: File = File(paths.dataDir, DEVICE_ID_FILENAME)
    private val leaseFile: File = File(paths.dataDir, LEASE_FILENAME)

    override val deviceId: String = loadOrCreateDeviceId()

    private val _state = MutableStateFlow<DesktopAccessKeyState>(loadInitialState())
    override val state: StateFlow<DesktopAccessKeyState> = _state.asStateFlow()

    override suspend fun initialize() {
        val current = checkLocalExpiry()
        if (!config.required && current is DesktopAccessKeyState.NotRequired) {
            return
        }
        if (current is DesktopAccessKeyState.Active) {
            verifyNow()
        }
    }

    override suspend fun activate(key: String): DesktopKeyActivationResult = mutex.withLock {
        val normalized = DesktopKeyLeaseVerifier.normalizeKeyInput(key)
            ?: return@withLock DesktopKeyActivationResult.Failed(
                DesktopKeyLockReason.INVALID_KEY,
                "Invalid key format.",
            )
        if (!config.isConfigured) {
            val msg = "Panda Auth service is not configured."
            if (config.required) {
                _state.value = DesktopAccessKeyState.Locked(DesktopKeyLockReason.SERVER_UNCONFIGURED, msg)
            }
            return@withLock DesktopKeyActivationResult.Failed(DesktopKeyLockReason.SERVER_UNCONFIGURED, msg)
        }

        return@withLock when (val response = pandaClient.validateKey(config, normalized, deviceId)) {
            is PandaValidationResult.Valid -> {
                val now = clock()
                val lease = buildSealedLease(response, previous = null, nowMs = now)
                persistLease(lease)
                _state.value = DesktopAccessKeyState.Active(lease, offlineGrace = false)
                logger.info(
                    TAG,
                    "Activated Panda key ${DesktopKeyLeaseVerifier.maskKey(lease.keyId)} " +
                        "(premium=${lease.premium}, keyless=${lease.keyless}, lifetime=${lease.lifetime})",
                )
                DesktopKeyActivationResult.Activated(lease)
            }
            is PandaValidationResult.Rejected -> {
                if (config.required && _state.value !is DesktopAccessKeyState.Active) {
                    _state.value = DesktopAccessKeyState.Locked(response.reason, response.message)
                }
                DesktopKeyActivationResult.Failed(response.reason, response.message)
            }
            is PandaValidationResult.TransientError -> {
                DesktopKeyActivationResult.Failed(DesktopKeyLockReason.NETWORK_ERROR, response.message)
            }
        }
    }

    override suspend fun verifyNow(): DesktopAccessKeyState = mutex.withLock {
        val activeLease = (_state.value as? DesktopAccessKeyState.Active)?.lease
            ?: readCachedLeaseOrNull()
        if (activeLease == null) {
            val next = unlockedOrMissingState()
            _state.value = next
            return@withLock next
        }

        val nowBeforeCall = clock()
        val localValidation = DesktopKeyLeaseVerifier.validateLease(
            lease = activeLease,
            expectedDeviceId = deviceId,
            expectedServiceId = config.normalizedPandaService,
            nowMs = nowBeforeCall,
            offlineGraceMs = offlineGraceMs,
            enforceOfflineGrace = false,
        )
        if (localValidation != DesktopLeaseValidationStatus.VALID) {
            deleteCachedLease()
            val next = lockedOrNotRequired(mapValidationToReason(localValidation))
            _state.value = next
            return@withLock next
        }

        if (!config.isConfigured) {
            val next = evaluateOfflineGrace(activeLease, nowBeforeCall)
            _state.value = next
            return@withLock next
        }

        val response = pandaClient.validateKey(config, activeLease.keyId, deviceId)
        val nextState = when (response) {
            is PandaValidationResult.Valid -> {
                val now = clock()
                val refreshed = buildSealedLease(response, previous = activeLease, nowMs = now)
                persistLease(refreshed)
                DesktopAccessKeyState.Active(refreshed, offlineGrace = false)
            }
            is PandaValidationResult.Rejected -> {
                if (response.reason == DesktopKeyLockReason.RATE_LIMITED) {
                    evaluateOfflineGrace(activeLease, clock())
                } else {
                    deleteCachedLease()
                    lockedOrNotRequired(response.reason, response.message)
                }
            }
            is PandaValidationResult.TransientError -> {
                logger.warn(TAG, "Panda Auth verification offline fallback: ${response.message}")
                evaluateOfflineGrace(activeLease, clock())
            }
        }
        _state.value = nextState
        return@withLock nextState
    }

    override suspend fun clearKey() = mutex.withLock {
        deleteCachedLease()
        _state.value = unlockedOrMissingState()
    }

    override fun checkLocalExpiry(): DesktopAccessKeyState {
        val current = _state.value
        if (current is DesktopAccessKeyState.Active) {
            val status = DesktopKeyLeaseVerifier.validateLease(
                lease = current.lease,
                expectedDeviceId = deviceId,
                expectedServiceId = config.normalizedPandaService,
                nowMs = clock(),
                offlineGraceMs = offlineGraceMs,
                enforceOfflineGrace = current.offlineGrace,
            )
            if (status != DesktopLeaseValidationStatus.VALID) {
                deleteCachedLease()
                val next = lockedOrNotRequired(mapValidationToReason(status))
                _state.value = next
                return next
            }
        }
        return current
    }

    override fun buildDirectGetKeyUrl(): String? = config.buildDirectGetKeyUrl(deviceId)

    override suspend fun resolveGetKeyUrl(): String? {
        val directUrl = buildDirectGetKeyUrl() ?: return null
        return cutyShortener.shortenOrFallback(directUrl, config)
    }

    private fun buildSealedLease(
        result: PandaValidationResult.Valid,
        previous: DesktopKeyLease?,
        nowMs: Long,
    ): DesktopKeyLease {
        val effectiveNow = maxOf(nowMs, result.serverTimeMs)
        val issuedAt = previous?.issuedAt?.takeIf { it > 0L } ?: effectiveNow
        val activatedAt = previous?.activatedAt?.takeIf { it > 0L } ?: effectiveNow
        val unsigned = DesktopKeyLease(
            version = DesktopKeyLease.CURRENT_VERSION,
            keyId = result.keyId,
            deviceId = deviceId,
            serviceId = config.normalizedPandaService,
            premium = result.isPremium,
            keyless = result.isKeyless,
            lifetime = result.isLifetime,
            note = result.note,
            issuedAt = issuedAt,
            activatedAt = activatedAt,
            expiresAt = if (result.isLifetime) 0L else result.expiresAtMs,
            lastVerifiedAt = effectiveNow,
            serverTime = result.serverTimeMs,
        )
        return DesktopKeyLeaseVerifier.sealLease(unsigned)
    }

    private fun evaluateOfflineGrace(lease: DesktopKeyLease, nowMs: Long): DesktopAccessKeyState {
        val graceStatus = DesktopKeyLeaseVerifier.validateLease(
            lease = lease,
            expectedDeviceId = deviceId,
            expectedServiceId = config.normalizedPandaService,
            nowMs = nowMs,
            offlineGraceMs = offlineGraceMs,
            enforceOfflineGrace = true,
        )
        return if (graceStatus == DesktopLeaseValidationStatus.VALID) {
            DesktopAccessKeyState.Active(lease, offlineGrace = true)
        } else {
            deleteCachedLease()
            lockedOrNotRequired(mapValidationToReason(graceStatus))
        }
    }

    private fun unlockedOrMissingState(): DesktopAccessKeyState {
        if (!config.required) return DesktopAccessKeyState.NotRequired
        return if (config.isConfigured) {
            DesktopAccessKeyState.Locked(DesktopKeyLockReason.NO_KEY)
        } else {
            DesktopAccessKeyState.Locked(DesktopKeyLockReason.SERVER_UNCONFIGURED)
        }
    }

    private fun lockedOrNotRequired(
        reason: DesktopKeyLockReason,
        message: String? = null,
    ): DesktopAccessKeyState = if (config.required) {
        DesktopAccessKeyState.Locked(reason, message)
    } else {
        DesktopAccessKeyState.NotRequired
    }

    private fun loadOrCreateDeviceId(): String {
        val existing = runCatching { AtomicFileStore.readTextOrNull(deviceIdFile)?.trim() }.getOrNull()
        if (!existing.isNullOrBlank() && DEVICE_ID_REGEX.matches(existing)) {
            return existing
        }
        val generated = "revera-${UUID.randomUUID()}"
        runCatching { AtomicFileStore.writeTextAtomically(deviceIdFile, generated) }
            .onFailure { logger.warn(TAG, "Failed to persist desktop deviceId: ${it.message}") }
        return generated
    }

    private fun loadInitialState(): DesktopAccessKeyState {
        val cached = readCachedLeaseOrNull()
        if (cached != null) {
            if (cached.version != DesktopKeyLease.CURRENT_VERSION) {
                deleteCachedLease()
                return unlockedOrMissingState()
            }
            val validation = DesktopKeyLeaseVerifier.validateLease(
                lease = cached,
                expectedDeviceId = deviceId,
                expectedServiceId = config.normalizedPandaService,
                nowMs = clock(),
                offlineGraceMs = offlineGraceMs,
                enforceOfflineGrace = true,
            )
            return if (validation == DesktopLeaseValidationStatus.VALID) {
                DesktopAccessKeyState.Active(cached, offlineGrace = true)
            } else {
                deleteCachedLease()
                lockedOrNotRequired(mapValidationToReason(validation))
            }
        }
        return unlockedOrMissingState()
    }

    private fun readCachedLeaseOrNull(): DesktopKeyLease? {
        val raw = runCatching { AtomicFileStore.readTextOrNull(leaseFile) }.getOrNull() ?: return null
        if (raw.isBlank()) return null
        return runCatching { json.decodeFromString<DesktopKeyLease>(raw) }.getOrNull()
    }

    private fun persistLease(lease: DesktopKeyLease) {
        runCatching { AtomicFileStore.writeTextAtomically(leaseFile, json.encodeToString(lease)) }
            .onFailure { logger.warn(TAG, "Failed to persist key lease: ${it.message}") }
    }

    private fun deleteCachedLease() {
        runCatching {
            if (leaseFile.exists()) {
                leaseFile.delete()
            }
        }
    }

    private fun mapValidationToReason(status: DesktopLeaseValidationStatus): DesktopKeyLockReason = when (status) {
        DesktopLeaseValidationStatus.VALID -> DesktopKeyLockReason.NO_KEY
        DesktopLeaseValidationStatus.EXPIRED,
        DesktopLeaseValidationStatus.OFFLINE_GRACE_EXPIRED -> DesktopKeyLockReason.EXPIRED
        DesktopLeaseValidationStatus.DEVICE_MISMATCH -> DesktopKeyLockReason.BOUND_OTHER_DEVICE
        DesktopLeaseValidationStatus.SERVICE_MISMATCH,
        DesktopLeaseValidationStatus.KEY_MISMATCH,
        DesktopLeaseValidationStatus.INVALID_SIGNATURE,
        DesktopLeaseValidationStatus.MALFORMED -> DesktopKeyLockReason.TAMPERED
    }

    companion object {
        private const val TAG = "DesktopAccessKey"
        private const val DEVICE_ID_FILENAME = "device-id.txt"
        private const val LEASE_FILENAME = "access-lease.json"
        private val DEVICE_ID_REGEX = Regex("""^[A-Za-z0-9._:-]{8,128}$""")
    }
}
