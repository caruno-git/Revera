package app.revera.desktop.keys

import app.revera.desktop.contracts.DesktopKeyLease
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class DesktopLeaseValidationStatus {
    VALID,
    MALFORMED,
    KEY_MISMATCH,
    DEVICE_MISMATCH,
    SERVICE_MISMATCH,
    INVALID_SIGNATURE,
    EXPIRED,
    OFFLINE_GRACE_EXPIRED,
}

object DesktopKeyLeaseVerifier {
    const val KEYLESS_KEY_ID = "KEYLESS"
    const val DEFAULT_OFFLINE_GRACE_MS = 24L * 60L * 60L * 1000L

    private const val MIN_KEY_LENGTH = 4
    private const val MAX_KEY_LENGTH = 190
    private const val LEASE_MAC_ALGORITHM = "HmacSHA256"
    private const val LEASE_MAC_CONTEXT = "revera-panda-lease-v2::5f91c2a7d4e8b306"

    /**
     * Panda Auth keys can be case-sensitive and up to 190 chars without control characters.
     */
    fun normalizeKeyInput(raw: String): String? {
        val cleaned = raw.trim()
        if (cleaned.length !in MIN_KEY_LENGTH..MAX_KEY_LENGTH) return null
        if (cleaned.any { it.isISOControl() || it.isWhitespace() }) return null
        return cleaned
    }

    fun maskKey(keyId: String): String {
        val trimmed = keyId.trim()
        if (trimmed.equals(KEYLESS_KEY_ID, ignoreCase = true)) return KEYLESS_KEY_ID
        if (trimmed.length <= 8) return trimmed
        val prefix = trimmed.take(4)
        val suffix = trimmed.takeLast(4)
        return "$prefix-\u2022\u2022\u2022\u2022-\u2022\u2022\u2022\u2022-$suffix"
    }

    fun canonicalPayload(lease: DesktopKeyLease): String = listOf(
        "panda-key-v2",
        lease.serviceId,
        lease.keyId,
        lease.deviceId,
        lease.premium.toString(),
        lease.keyless.toString(),
        lease.lifetime.toString(),
        lease.issuedAt.toString(),
        lease.activatedAt.toString(),
        lease.expiresAt.toString(),
        lease.lastVerifiedAt.toString(),
    ).joinToString("\n")

    fun sealLease(lease: DesktopKeyLease): DesktopKeyLease {
        val normalized = lease.copy(version = DesktopKeyLease.CURRENT_VERSION)
        return normalized.copy(signature = computeMac(normalized))
    }

    fun computeMac(lease: DesktopKeyLease): String {
        val secretSeed = "$LEASE_MAC_CONTEXT:${lease.serviceId}:${lease.deviceId}"
        val keyBytes = MessageDigest.getInstance("SHA-256").digest(secretSeed.toByteArray(Charsets.UTF_8))
        val mac = Mac.getInstance(LEASE_MAC_ALGORITHM)
        mac.init(SecretKeySpec(keyBytes, LEASE_MAC_ALGORITHM))
        val digest = mac.doFinal(canonicalPayload(lease).toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(digest)
    }

    fun verifyMac(lease: DesktopKeyLease): Boolean {
        val actual = lease.signature.trim()
        if (actual.isEmpty()) return false
        val expected = computeMac(lease)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            actual.toByteArray(Charsets.UTF_8),
        )
    }

    fun validateLease(
        lease: DesktopKeyLease,
        expectedDeviceId: String,
        expectedServiceId: String,
        nowMs: Long,
        expectedKeyId: String? = null,
        offlineGraceMs: Long = DEFAULT_OFFLINE_GRACE_MS,
        enforceOfflineGrace: Boolean = false,
    ): DesktopLeaseValidationStatus {
        if (lease.version != DesktopKeyLease.CURRENT_VERSION) return DesktopLeaseValidationStatus.MALFORMED
        if (lease.keyId.isBlank() || lease.deviceId.isBlank() || lease.serviceId.isBlank()) {
            return DesktopLeaseValidationStatus.MALFORMED
        }
        if (lease.issuedAt <= 0L || lease.activatedAt <= 0L || lease.lastVerifiedAt <= 0L) {
            return DesktopLeaseValidationStatus.MALFORMED
        }
        if (!lease.lifetime && lease.expiresAt <= lease.issuedAt) {
            return DesktopLeaseValidationStatus.MALFORMED
        }
        if (expectedServiceId.isNotBlank() && lease.serviceId != expectedServiceId) {
            return DesktopLeaseValidationStatus.SERVICE_MISMATCH
        }
        if (expectedKeyId != null && lease.keyId != expectedKeyId) {
            return DesktopLeaseValidationStatus.KEY_MISMATCH
        }
        if (lease.deviceId != expectedDeviceId) {
            return DesktopLeaseValidationStatus.DEVICE_MISMATCH
        }
        if (!verifyMac(lease)) {
            return DesktopLeaseValidationStatus.INVALID_SIGNATURE
        }
        val effectiveNow = maxOf(nowMs, lease.serverTime)
        if (!lease.lifetime && effectiveNow >= lease.expiresAt) {
            return DesktopLeaseValidationStatus.EXPIRED
        }
        if (enforceOfflineGrace && offlineGraceMs > 0L) {
            val elapsedSinceVerify = effectiveNow - lease.lastVerifiedAt
            if (elapsedSinceVerify > offlineGraceMs) {
                return DesktopLeaseValidationStatus.OFFLINE_GRACE_EXPIRED
            }
        }
        return DesktopLeaseValidationStatus.VALID
    }
}
