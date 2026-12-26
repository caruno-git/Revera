/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.host

import app.myspoti.host.cdp.CdpHost
import app.myspoti.pass.PassCookie
import app.myspoti.pass.PassInvite
import app.myspoti.pass.PassPayload
import app.myspoti.pass.PassServer
import app.revera.desktop.contracts.DesktopLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.Closeable
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

sealed interface PassReceiveStatus {
    data object Idle : PassReceiveStatus

    data class Listening(
        val invite: PassInvite,
        val inviteUri: String,
        val deviceName: String,
        val hostAddress: String,
    ) : PassReceiveStatus

    data class Completed(
        val fromDevice: String,
        val cookieCount: Int,
        val extensionCount: Int,
    ) : PassReceiveStatus

    data class Failed(
        val message: String,
    ) : PassReceiveStatus

    data object Cancelled : PassReceiveStatus
}

class DesktopPassReceiver(
    private val logger: DesktopLogger,
    private val cdpHostProvider: () -> CdpHost? = { null },
    private val onCookiesReceived: suspend (cookies: List<PassCookie>, appliedDirectly: Boolean) -> Unit = { _, _ -> },
    private val onExtensionZip: suspend (id: String, zipBytes: ByteArray) -> Unit = { _, _ -> },
    private val hostAddressProvider: () -> String? = { PassInvite.localAddress() },
    private val lifetimeMs: Long = DEFAULT_LIFETIME_MS,
    private val applyTimeoutMs: Long = DEFAULT_APPLY_TIMEOUT_MS,
) : Closeable {
    private val lock = Any()
    private val sessionIds = AtomicLong(0L)
    private var activeSessionId = 0L
    private var cancelledSessionId = -1L
    private var activeServer: PassServer? = null
    private var currentInvite: PassInvite? = null

    private val _status = MutableStateFlow<PassReceiveStatus>(PassReceiveStatus.Idle)
    val status: StateFlow<PassReceiveStatus> = _status.asStateFlow()

    fun activeInvite(): PassInvite? = synchronized(lock) { currentInvite }

    fun start(deviceName: String): PassReceiveStatus.Listening {
        val cleanName = deviceName.trim().ifEmpty { DEFAULT_DEVICE_NAME }.take(MAX_DEVICE_NAME_LENGTH)
        val hostAddress = hostAddressProvider()?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalStateException("No local network address available for QR pairing")

        val previousServer: PassServer?
        val sessionId: Long
        synchronized(lock) {
            previousServer = activeServer
            activeServer = null
            currentInvite = null
            sessionId = sessionIds.incrementAndGet()
            activeSessionId = sessionId
            cancelledSessionId = -1L
        }
        previousServer?.stop()

        val server = PassServer(
            deviceName = cleanName,
            onPayload = { payload -> handlePayload(sessionId, payload) },
            lifetimeMs = lifetimeMs,
            onDone = { payload -> handleDone(sessionId, payload) },
            host = hostAddress,
        ).start()

        val invite = server.invite
        val inviteUri = invite.toText()
        val listening = PassReceiveStatus.Listening(
            invite = invite,
            inviteUri = inviteUri,
            deviceName = cleanName,
            hostAddress = hostAddress,
        )

        val shouldStop = synchronized(lock) {
            if (activeSessionId == sessionId) {
                activeServer = server
                currentInvite = invite
                _status.value = listening
                false
            } else {
                true
            }
        }
        if (shouldStop) {
            server.stop()
            throw IllegalStateException("QR pairing session was superseded before startup completed")
        }

        logger.info(TAG, "Listening for Revera Pass transfer on $hostAddress:${invite.port} as $cleanName")
        return listening
    }

    fun cancel() {
        val serverToStop: PassServer?
        synchronized(lock) {
            cancelledSessionId = activeSessionId
            serverToStop = activeServer
            activeServer = null
            currentInvite = null
            if (_status.value is PassReceiveStatus.Listening) {
                _status.value = PassReceiveStatus.Cancelled
            }
        }
        serverToStop?.stop()
    }

    override fun close() {
        cancel()
    }

    private fun handlePayload(sessionId: Long, payload: PassPayload): Boolean {
        val isCurrent = synchronized(lock) { activeSessionId == sessionId }
        if (!isCurrent) return false

        return try {
            runBlocking(Dispatchers.IO) {
                withTimeout(applyTimeoutMs) {
                    applyPayload(payload)
                }
            }
            true
        } catch (e: TimeoutCancellationException) {
            logger.error(TAG, "Timed out applying received Pass payload", e)
            synchronized(lock) {
                if (activeSessionId == sessionId) {
                    _status.value = PassReceiveStatus.Failed("Timed out applying received transfer")
                }
            }
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error(TAG, "Failed to apply received Pass payload: ${e.message}", e)
            synchronized(lock) {
                if (activeSessionId == sessionId) {
                    _status.value = PassReceiveStatus.Failed(
                        e.message?.takeIf { it.isNotBlank() } ?: "Failed to apply received transfer",
                    )
                }
            }
            false
        }
    }

    private suspend fun applyPayload(payload: PassPayload) {
        val validCookies = payload.cookies.filter { it.name.isNotBlank() }
        if (validCookies.isNotEmpty()) {
            val cdpHost = cdpHostProvider()
            if (cdpHost != null) {
                applyCookies(cdpHost, validCookies)
            }
            onCookiesReceived(validCookies, cdpHost != null)
        }

        var deliveredExtensions = 0
        for (extension in payload.extensions) {
            val id = extension.id.trim()
            val encodedZip = extension.packageZip.trim()
            if (id.isEmpty() || encodedZip.isEmpty()) continue
            val zipBytes = decodeBase64(encodedZip)
            onExtensionZip(id, zipBytes)
            deliveredExtensions++
        }

        logger.info(
            TAG,
            "Applied Pass payload from '${payload.from.trim().ifEmpty { "unknown" }}' " +
                "(${validCookies.size} cookie(s), $deliveredExtensions extension(s))",
        )
    }

    private fun handleDone(sessionId: Long, payload: PassPayload?) {
        synchronized(lock) {
            if (activeSessionId != sessionId) return
            activeServer = null
            currentInvite = null
            if (payload != null) {
                val cookieCount = payload.cookies.count { it.name.isNotBlank() }
                val extensionCount = payload.extensions.count {
                    it.id.isNotBlank() && it.packageZip.isNotBlank()
                }
                _status.value = PassReceiveStatus.Completed(
                    fromDevice = payload.from.trim(),
                    cookieCount = cookieCount,
                    extensionCount = extensionCount,
                )
            } else if (cancelledSessionId == sessionId) {
                _status.value = PassReceiveStatus.Cancelled
            } else if (_status.value is PassReceiveStatus.Listening) {
                _status.value = PassReceiveStatus.Failed("QR pairing expired before a transfer arrived")
            }
        }
    }

    companion object {
        private const val TAG = "PassReceiver"
        private const val DEFAULT_DEVICE_NAME = "Revera Desktop"
        private const val MAX_DEVICE_NAME_LENGTH = 40
        const val SPOTIFY_COOKIE_DOMAIN = ".spotify.com"
        const val DEFAULT_LIFETIME_MS = 10 * 60_000L
        const val DEFAULT_APPLY_TIMEOUT_MS = 25_000L

        suspend fun applyCookies(cdpHost: CdpHost, cookies: List<PassCookie>) {
            val pairs = cookies
                .asSequence()
                .map { it.name.trim() to it.value }
                .filter { (name, _) -> name.isNotEmpty() }
                .toList()
            if (pairs.isEmpty()) return
            cdpHost.setCookies(pairs, SPOTIFY_COOKIE_DOMAIN)
        }

        internal fun decodeBase64(encoded: String): ByteArray {
            return try {
                Base64.getDecoder().decode(encoded)
            } catch (_: IllegalArgumentException) {
                Base64.getUrlDecoder().decode(encoded)
            }
        }
    }
}
