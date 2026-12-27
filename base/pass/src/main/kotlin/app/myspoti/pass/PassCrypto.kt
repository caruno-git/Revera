package app.myspoti.pass

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The transfer's encryption: ECDH on P-256 between the receiver's key (in its QR code) and a key
 * the sender makes for this one transfer, HKDF-SHA256 over the shared secret with the QR code's
 * one-time token, then AES-256-GCM with the token as associated data. P-256 because every Android
 * version and every JVM has it. Whoever did not see the QR code can neither read nor forge it.
 */
object PassCrypto {
    private val random = SecureRandom()
    private const val INFO = "orpheon-pass-v1"
    private const val NONCE_BYTES = 12
    private const val KEY_BYTES = 32
    private const val GCM_TAG_BYTES = 16
    private const val GCM_TAG_BITS = 128

    fun keyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()

    fun randomBytes(n: Int): ByteArray {
        require(n >= 0) { "length must be non-negative" }
        return ByteArray(n).also(random::nextBytes)
    }

    fun publicKey(encoded: ByteArray): PublicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))

    /** What the sender posts: its public key, the nonce and the ciphertext. */
    class Sealed(val senderKey: ByteArray, val nonce: ByteArray, val box: ByteArray)

    fun seal(receiverKey: ByteArray, token: ByteArray, plain: ByteArray): Sealed {
        val mine = keyPair()
        val key = derive(mine, publicKey(receiverKey), token)
        try {
            val nonce = randomBytes(NONCE_BYTES)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
                updateAAD(token)
            }
            return Sealed(mine.public.encoded, nonce, c.doFinal(plain))
        } finally {
            key.fill(0)
        }
    }

    /** Throws when the box was not sealed for [mine] and [token] (a forged or altered transfer). */
    fun open(mine: KeyPair, token: ByteArray, sealed: Sealed): ByteArray {
        require(sealed.nonce.size == NONCE_BYTES) { "invalid nonce length" }
        require(sealed.box.size >= GCM_TAG_BYTES) { "ciphertext too short" }
        val key = derive(mine, publicKey(sealed.senderKey), token)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, sealed.nonce))
                updateAAD(token)
            }
            return c.doFinal(sealed.box)
        } finally {
            key.fill(0)
        }
    }

    private fun derive(mine: KeyPair, theirs: PublicKey, token: ByteArray): ByteArray {
        val shared = KeyAgreement.getInstance("ECDH").apply { init(mine.private); doPhase(theirs, true) }.generateSecret()
        var prk: ByteArray? = null
        try {
            // HKDF (RFC 5869): extract with the token as salt, one block of expand.
            val extracted = hmac(token, shared)
            prk = extracted
            return hmac(extracted, INFO.encodeToByteArray() + byteArrayOf(1)).copyOf(KEY_BYTES)
        } finally {
            shared.fill(0)
            prk?.fill(0)
        }
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
}
