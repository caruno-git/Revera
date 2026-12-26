package app.revera.desktop.keys

import app.revera.desktop.contracts.DesktopKeyLease
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

enum class DesktopLeaseValidationStatus {
    VALID,
    MALFORMED,
    KEY_MISMATCH,
    DEVICE_MISMATCH,
    INVALID_SIGNATURE,
    EXPIRED,
}

object DesktopKeyLeaseVerifier {
    private val KEY_REGEX = Regex("""^[A-Z0-9._-]{4,128}$""")

    fun normalizeKeyInput(raw: String): String? {
        val cleaned = raw.trim().uppercase()
        return cleaned.takeIf { KEY_REGEX.matches(it) }
    }

    fun maskKey(keyId: String): String {
        val trimmed = keyId.trim()
        if (trimmed.length <= 8) return trimmed
        val prefix = trimmed.take(4)
        val suffix = trimmed.takeLast(4)
        return "$prefix-\u2022\u2022\u2022\u2022-\u2022\u2022\u2022\u2022-$suffix"
    }

    fun canonicalPayload(lease: DesktopKeyLease): String = listOf(
        "yoto-key-v1",
        lease.keyId,
        lease.deviceId,
        lease.telegramUserId,
        lease.issuedAt.toString(),
        lease.activatedAt.toString(),
        lease.expiresAt.toString(),
    ).joinToString("\n")

    fun verifySignature(
        payload: String,
        signatureB64: String,
        publicKeyB64: String,
    ): Boolean {
        val trimmedSig = signatureB64.trim()
        val trimmedKey = publicKeyB64.trim()
        if (trimmedSig.isEmpty() || trimmedKey.isEmpty()) return false
        return runCatching {
            val decoder = Base64.getDecoder()
            val keyBytes = decoder.decode(trimmedKey)
            val sigBytes = decoder.decode(trimmedSig)
            val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(keyBytes))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(pubKey)
            verifier.update(payload.toByteArray(Charsets.UTF_8))
            verifier.verify(sigBytes)
        }.getOrDefault(false)
    }

    fun validateLease(
        lease: DesktopKeyLease,
        expectedDeviceId: String,
        pinnedPublicKeyB64: String,
        nowMs: Long,
        expectedKeyId: String? = null,
    ): DesktopLeaseValidationStatus {
        if (lease.version != 1) return DesktopLeaseValidationStatus.MALFORMED
        if (lease.keyId.isBlank() || lease.deviceId.isBlank()) return DesktopLeaseValidationStatus.MALFORMED
        if (lease.issuedAt <= 0L || lease.activatedAt <= 0L || lease.expiresAt <= lease.issuedAt) {
            return DesktopLeaseValidationStatus.MALFORMED
        }
        if (expectedKeyId != null && !lease.keyId.equals(expectedKeyId, ignoreCase = false)) {
            return DesktopLeaseValidationStatus.KEY_MISMATCH
        }
        if (lease.deviceId != expectedDeviceId) {
            return DesktopLeaseValidationStatus.DEVICE_MISMATCH
        }
        val payload = canonicalPayload(lease)
        if (!verifySignature(payload, lease.signature, pinnedPublicKeyB64)) {
            return DesktopLeaseValidationStatus.INVALID_SIGNATURE
        }
        val effectiveNow = maxOf(nowMs, lease.serverTime)
        if (effectiveNow >= lease.expiresAt) {
            return DesktopLeaseValidationStatus.EXPIRED
        }
        return DesktopLeaseValidationStatus.VALID
    }
}
