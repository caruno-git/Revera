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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
private data class DesktopKeyActionRequest(
    val key: String,
    val deviceId: String,
)

@Serializable
private data class DesktopKeyErrorResponse(
    val error: String = "",
)

class DesktopAccessKeyManager(
    private val paths: DesktopPaths,
    override val config: DesktopAccessKeyConfig,
    httpClient: OkHttpClient,
    private val logger: DesktopLogger,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : DesktopAccessKeyService {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val scopedClient = httpClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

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
            val locked = DesktopAccessKeyState.Locked(
                DesktopKeyLockReason.SERVER_UNCONFIGURED,
                "Key server is not configured.",
            )
            if (config.required) {
                _state.value = locked
            }
            return@withLock DesktopKeyActivationResult.Failed(
                DesktopKeyLockReason.SERVER_UNCONFIGURED,
                "Key server is not configured.",
            )
        }

        val response = executeKeyCall("/api/v1/keys/activate", normalized)
        return@withLock when (response) {
            is RemoteKeyCallResult.Success -> {
                val now = clock()
                val validation = DesktopKeyLeaseVerifier.validateLease(
                    lease = response.lease,
                    expectedDeviceId = deviceId,
                    pinnedPublicKeyB64 = config.publicKeyB64,
                    nowMs = now,
                    expectedKeyId = normalized,
                )
                if (validation != DesktopLeaseValidationStatus.VALID) {
                    val reason = mapValidationToReason(validation)
                    val msg = "Key signature or lease validation failed ($validation)."
                    logger.warn(TAG, msg)
                    if (config.required) {
                        _state.value = DesktopAccessKeyState.Locked(reason, msg)
                    }
                    DesktopKeyActivationResult.Failed(reason, msg)
                } else {
                    persistLease(response.rawJson)
                    _state.value = DesktopAccessKeyState.Active(response.lease, offlineGrace = false)
                    logger.info(TAG, "Activated key ${DesktopKeyLeaseVerifier.maskKey(response.lease.keyId)}")
                    DesktopKeyActivationResult.Activated(response.lease)
                }
            }
            is RemoteKeyCallResult.Rejected -> {
                if (config.required && _state.value !is DesktopAccessKeyState.Active) {
                    _state.value = DesktopAccessKeyState.Locked(response.reason, response.message)
                }
                DesktopKeyActivationResult.Failed(response.reason, response.message)
            }
            is RemoteKeyCallResult.TransientError -> {
                DesktopKeyActivationResult.Failed(DesktopKeyLockReason.NETWORK_ERROR, response.message)
            }
        }
    }

    override suspend fun verifyNow(): DesktopAccessKeyState = mutex.withLock {
        val activeLease = (_state.value as? DesktopAccessKeyState.Active)?.lease
            ?: readCachedLeaseOrNull()
        if (activeLease == null) {
            val next = if (config.required) {
                if (config.isConfigured) {
                    DesktopAccessKeyState.Locked(DesktopKeyLockReason.NO_KEY)
                } else {
                    DesktopAccessKeyState.Locked(DesktopKeyLockReason.SERVER_UNCONFIGURED)
                }
            } else {
                DesktopAccessKeyState.NotRequired
            }
            _state.value = next
            return@withLock next
        }

        val nowBeforeCall = clock()
        val localValidation = DesktopKeyLeaseVerifier.validateLease(
            lease = activeLease,
            expectedDeviceId = deviceId,
            pinnedPublicKeyB64 = config.publicKeyB64,
            nowMs = nowBeforeCall,
        )
        if (localValidation != DesktopLeaseValidationStatus.VALID) {
            deleteCachedLease()
            val next = if (config.required) {
                DesktopAccessKeyState.Locked(mapValidationToReason(localValidation))
            } else {
                DesktopAccessKeyState.NotRequired
            }
            _state.value = next
            return@withLock next
        }

        if (!config.isConfigured) {
            val next = DesktopAccessKeyState.Active(activeLease, offlineGrace = true)
            _state.value = next
            return@withLock next
        }

        val response = executeKeyCall("/api/v1/keys/verify", activeLease.keyId)
        val nextState = when (response) {
            is RemoteKeyCallResult.Success -> {
                val now = clock()
                val remoteValidation = DesktopKeyLeaseVerifier.validateLease(
                    lease = response.lease,
                    expectedDeviceId = deviceId,
                    pinnedPublicKeyB64 = config.publicKeyB64,
                    nowMs = now,
                    expectedKeyId = activeLease.keyId,
                )
                if (remoteValidation == DesktopLeaseValidationStatus.VALID) {
                    persistLease(response.rawJson)
                    DesktopAccessKeyState.Active(response.lease, offlineGrace = false)
                } else {
                    deleteCachedLease()
                    if (config.required) {
                        DesktopAccessKeyState.Locked(mapValidationToReason(remoteValidation))
                    } else {
                        DesktopAccessKeyState.NotRequired
                    }
                }
            }
            is RemoteKeyCallResult.Rejected -> {
                if (response.reason == DesktopKeyLockReason.RATE_LIMITED) {
                    if (clock() < activeLease.expiresAt) {
                        DesktopAccessKeyState.Active(activeLease, offlineGrace = true)
                    } else {
                        deleteCachedLease()
                        if (config.required) DesktopAccessKeyState.Locked(DesktopKeyLockReason.EXPIRED)
                        else DesktopAccessKeyState.NotRequired
                    }
                } else {
                    deleteCachedLease()
                    if (config.required) {
                        DesktopAccessKeyState.Locked(response.reason, response.message)
                    } else {
                        DesktopAccessKeyState.NotRequired
                    }
                }
            }
            is RemoteKeyCallResult.TransientError -> {
                logger.warn(TAG, "Key verification offline fallback: ${response.message}")
                if (clock() < activeLease.expiresAt) {
                    DesktopAccessKeyState.Active(activeLease, offlineGrace = true)
                } else {
                    deleteCachedLease()
                    if (config.required) {
                        DesktopAccessKeyState.Locked(DesktopKeyLockReason.EXPIRED)
                    } else {
                        DesktopAccessKeyState.NotRequired
                    }
                }
            }
        }
        _state.value = nextState
        return@withLock nextState
    }

    override suspend fun clearKey() = mutex.withLock {
        deleteCachedLease()
        _state.value = if (config.required) {
            if (config.isConfigured) {
                DesktopAccessKeyState.Locked(DesktopKeyLockReason.NO_KEY)
            } else {
                DesktopAccessKeyState.Locked(DesktopKeyLockReason.SERVER_UNCONFIGURED)
            }
        } else {
            DesktopAccessKeyState.NotRequired
        }
    }

    override fun checkLocalExpiry(): DesktopAccessKeyState {
        val current = _state.value
        if (current is DesktopAccessKeyState.Active) {
            val status = DesktopKeyLeaseVerifier.validateLease(
                lease = current.lease,
                expectedDeviceId = deviceId,
                pinnedPublicKeyB64 = config.publicKeyB64,
                nowMs = clock(),
            )
            if (status != DesktopLeaseValidationStatus.VALID) {
                deleteCachedLease()
                val next = if (config.required) {
                    DesktopAccessKeyState.Locked(mapValidationToReason(status))
                } else {
                    DesktopAccessKeyState.NotRequired
                }
                _state.value = next
                return next
            }
        }
        return current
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
            val validation = DesktopKeyLeaseVerifier.validateLease(
                lease = cached,
                expectedDeviceId = deviceId,
                pinnedPublicKeyB64 = config.publicKeyB64,
                nowMs = clock(),
            )
            return if (validation == DesktopLeaseValidationStatus.VALID) {
                DesktopAccessKeyState.Active(cached, offlineGrace = true)
            } else {
                deleteCachedLease()
                if (config.required) {
                    DesktopAccessKeyState.Locked(mapValidationToReason(validation))
                } else {
                    DesktopAccessKeyState.NotRequired
                }
            }
        }
        if (!config.required) {
            return DesktopAccessKeyState.NotRequired
        }
        if (!config.isConfigured) {
            return DesktopAccessKeyState.Locked(DesktopKeyLockReason.SERVER_UNCONFIGURED)
        }
        return DesktopAccessKeyState.Locked(DesktopKeyLockReason.NO_KEY)
    }

    private fun readCachedLeaseOrNull(): DesktopKeyLease? {
        val raw = runCatching { AtomicFileStore.readTextOrNull(leaseFile) }.getOrNull() ?: return null
        if (raw.isBlank()) return null
        return runCatching { json.decodeFromString<DesktopKeyLease>(raw) }.getOrNull()
    }

    private fun persistLease(rawJson: String) {
        runCatching { AtomicFileStore.writeTextAtomically(leaseFile, rawJson) }
            .onFailure { logger.warn(TAG, "Failed to persist key lease: ${it.message}") }
    }

    private fun deleteCachedLease() {
        runCatching {
            if (leaseFile.exists()) {
                leaseFile.delete()
            }
        }
    }

    private suspend fun executeKeyCall(path: String, key: String): RemoteKeyCallResult = withContext(Dispatchers.IO) {
        val payloadJson = json.encodeToString(DesktopKeyActionRequest(key = key, deviceId = deviceId))
        val url = "${config.normalizedServerUrl}$path"
        val request = try {
            Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .post(payloadJson.toRequestBody(JSON_MEDIA))
                .build()
        } catch (e: IllegalArgumentException) {
            return@withContext RemoteKeyCallResult.Rejected(
                DesktopKeyLockReason.SERVER_UNCONFIGURED,
                e.message ?: "Invalid key server URL.",
            )
        }

        try {
            scopedClient.newCall(request).execute().use { response ->
                val rawBody = response.body.string()
                if (response.code == 200) {
                    val lease = runCatching { json.decodeFromString<DesktopKeyLease>(rawBody) }.getOrNull()
                        ?: return@use RemoteKeyCallResult.Rejected(
                            DesktopKeyLockReason.TAMPERED,
                            "Malformed key lease from server.",
                        )
                    return@use RemoteKeyCallResult.Success(rawBody, lease)
                }
                val serverError = runCatching { json.decodeFromString<DesktopKeyErrorResponse>(rawBody).error }
                    .getOrDefault("")
                when (response.code) {
                    400, 404 -> RemoteKeyCallResult.Rejected(
                        DesktopKeyLockReason.INVALID_KEY,
                        serverError.ifBlank { "Invalid key." },
                    )
                    403 -> RemoteKeyCallResult.Rejected(
                        DesktopKeyLockReason.REVOKED,
                        serverError.ifBlank { "Key has been revoked." },
                    )
                    409 -> RemoteKeyCallResult.Rejected(
                        DesktopKeyLockReason.BOUND_OTHER_DEVICE,
                        serverError.ifBlank { "Key is bound to another device." },
                    )
                    410 -> RemoteKeyCallResult.Rejected(
                        DesktopKeyLockReason.EXPIRED,
                        serverError.ifBlank { "Key has expired." },
                    )
                    429 -> RemoteKeyCallResult.Rejected(
                        DesktopKeyLockReason.RATE_LIMITED,
                        serverError.ifBlank { "Too many attempts. Try again shortly." },
                    )
                    else -> RemoteKeyCallResult.TransientError("Server returned HTTP ${response.code}.")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            RemoteKeyCallResult.TransientError(e.message ?: "Network error.")
        } catch (e: Exception) {
            RemoteKeyCallResult.TransientError(e.message ?: "Unexpected key client error.")
        }
    }

    private fun mapValidationToReason(status: DesktopLeaseValidationStatus): DesktopKeyLockReason = when (status) {
        DesktopLeaseValidationStatus.VALID -> DesktopKeyLockReason.NO_KEY
        DesktopLeaseValidationStatus.EXPIRED -> DesktopKeyLockReason.EXPIRED
        DesktopLeaseValidationStatus.DEVICE_MISMATCH -> DesktopKeyLockReason.BOUND_OTHER_DEVICE
        DesktopLeaseValidationStatus.KEY_MISMATCH,
        DesktopLeaseValidationStatus.INVALID_SIGNATURE,
        DesktopLeaseValidationStatus.MALFORMED -> DesktopKeyLockReason.TAMPERED
    }

    private sealed interface RemoteKeyCallResult {
        data class Success(val rawJson: String, val lease: DesktopKeyLease) : RemoteKeyCallResult
        data class Rejected(val reason: DesktopKeyLockReason, val message: String) : RemoteKeyCallResult
        data class TransientError(val message: String) : RemoteKeyCallResult
    }

    companion object {
        private const val TAG = "DesktopAccessKey"
        private const val DEVICE_ID_FILENAME = "device-id.txt"
        private const val LEASE_FILENAME = "access-lease.json"
        private val DEVICE_ID_REGEX = Regex("""^[A-Za-z0-9._:-]{8,128}$""")
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
