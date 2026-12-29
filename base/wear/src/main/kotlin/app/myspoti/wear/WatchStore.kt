package app.myspoti.wear

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * What the watch keeps between two runs of its app: the session the phone gave (sealed with a key
 * of the watch's own keystore, which never leaves it), how to reach the phone over the Wi-Fi, and
 * the last playlists and songs read (so a list plays from the watch's extensions without the phone).
 */
class WatchStore(context: Context) {
    private val dir = File(context.filesDir, "watch").apply { mkdirs() }

    private fun key(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(Companion) {
            cachedKey?.let { return@synchronized it }
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val resolved = (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
            }.generateKey()
            cachedKey = resolved
            resolved
        }
    }

    /** Kept sealed: a session or the Wi-Fi link's secret. */
    fun putSecret(name: String, text: String?) = runCatching {
        val target = File(dir, "$name.bin")
        if (text == null) {
            target.delete()
            return@runCatching
        }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val box = c.doFinal(text.encodeToByteArray())
        val iv = c.iv
        val out = ByteArray(1 + iv.size + box.size)
        out[0] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(box, 0, out, 1 + iv.size, box.size)
        writeAtomically(target, out)
    }

    fun secret(name: String): String? = runCatching {
        val b = File(dir, "$name.bin").takeIf { it.isFile }?.readBytes() ?: return null
        if (b.size <= 1) return null
        val n = b[0].toInt() and 0xFF
        if (n <= 0 || 1 + n >= b.size) return null
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 1, n)) }
        c.doFinal(b, 1 + n, b.size - 1 - n).decodeToString()
    }.getOrNull()

    /** Kept as it is: lists of playlists and songs (nothing secret). */
    fun put(name: String, text: String) = runCatching { writeAtomically(File(dir, safe(name)), text.encodeToByteArray()) }
    fun get(name: String): String? = runCatching { File(dir, safe(name)).takeIf { it.isFile }?.readText() }.getOrNull()

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(dir, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun safe(name: String) = buildString(name.length + 5) {
        for (ch in name) append(if (ch.isLetterOrDigit() || ch == '-' || ch == '_') ch else '_')
        append(".json")
    }

    private companion object {
        const val ALIAS = "orpheon-watch"
        @Volatile var cachedKey: SecretKey? = null
    }
}
