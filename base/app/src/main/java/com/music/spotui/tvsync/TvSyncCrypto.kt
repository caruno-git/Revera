package com.music.spotui.tvsync

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Clean-room AES-256-GCM + HKDF-SHA256 transport crypto for encrypted LAN Phone <-> TV sync.
 */
object TvSyncCrypto {
    private const val AES_KEY_BYTES = 32
    private const val GCM_NONCE_BYTES = 12
    private const val GCM_TAG_BYTES = 16
    private const val GCM_TAG_BITS = 128

    private val DEFAULT_INFO = "revera-tvsync-v1".toByteArray(Charsets.UTF_8)
    private val ZERO_SALT = ByteArray(AES_KEY_BYTES)
    private val random = SecureRandom()
    private val aesGcmCipher = object : ThreadLocal<Cipher>() {
        override fun initialValue(): Cipher = Cipher.getInstance("AES/GCM/NoPadding")
    }
    private val hmacMac = object : ThreadLocal<Mac>() {
        override fun initialValue(): Mac = Mac.getInstance("HmacSHA256")
    }

    fun generatePairingSecret(bytes: Int = 32): ByteArray {
        require(bytes > 0) { "Secret length must be positive" }
        return ByteArray(bytes).also { random.nextBytes(it) }
    }

    /**
     * Derives a 256-bit session key from a shared pairing secret and salt via HKDF-SHA256.
     */
    fun deriveSessionKey(secret: ByteArray, salt: ByteArray, info: ByteArray = DEFAULT_INFO): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ZERO_SALT else salt
        val prk = hmacSha256(effectiveSalt, secret)
        try {
            val mac = checkNotNull(hmacMac.get())
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(info)
            mac.update(1.toByte())
            val t1 = mac.doFinal()
            return if (t1.size == AES_KEY_BYTES) t1 else t1.copyOf(AES_KEY_BYTES)
        } finally {
            prk.fill(0)
        }
    }

    /**
     * Encrypts [plaintext] with AES-256-GCM and prepends the random 12-byte nonce.
     */
    fun encrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray? = null): ByteArray {
        require(key.size == AES_KEY_BYTES) { "AES-256 key must be 32 bytes" }
        val nonce = ByteArray(GCM_NONCE_BYTES).also { random.nextBytes(it) }
        val cipher = checkNotNull(aesGcmCipher.get())
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
        if (aad != null) cipher.updateAAD(aad)
        val out = ByteArray(GCM_NONCE_BYTES + cipher.getOutputSize(plaintext.size))
        System.arraycopy(nonce, 0, out, 0, GCM_NONCE_BYTES)
        val written = cipher.doFinal(plaintext, 0, plaintext.size, out, GCM_NONCE_BYTES)
        val total = GCM_NONCE_BYTES + written
        return if (total == out.size) out else out.copyOf(total)
    }

    /**
     * Decrypts a payload produced by [encrypt] (12-byte nonce || ciphertext || 16-byte tag).
     */
    fun decrypt(key: ByteArray, payload: ByteArray, aad: ByteArray? = null): ByteArray {
        require(key.size == AES_KEY_BYTES) { "AES-256 key must be 32 bytes" }
        require(payload.size >= GCM_NONCE_BYTES + GCM_TAG_BYTES) { "Encrypted payload too short" }
        val cipher = checkNotNull(aesGcmCipher.get())
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, payload, 0, GCM_NONCE_BYTES))
        if (aad != null) cipher.updateAAD(aad)
        return cipher.doFinal(payload, GCM_NONCE_BYTES, payload.size - GCM_NONCE_BYTES)
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = checkNotNull(hmacMac.get())
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}
