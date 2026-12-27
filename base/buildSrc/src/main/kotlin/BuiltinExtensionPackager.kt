import org.gradle.api.GradleException
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object BuiltinExtensionPackager {

    private const val MAX_PACKAGE_BYTES = 2 * 1024 * 1024
    // Fixed timestamp: 1980-01-01 00:00:00 UTC (matches sign_builtin.py)
    private const val FIXED_ZIP_ENTRY_TIME_MS = 315532800000L

    data class PackagedExtension(
        val id: String,
        val targetName: String,
        val sizeBytes: Int,
    )

    fun packageExtension(dir: File, out: File, privateKey: PrivateKey): PackagedExtension? {
        val manifestFile = File(dir, "manifest.json")
        if (!manifestFile.isFile) return null
        val manifestText = manifestFile.readText(StandardCharsets.UTF_8).normalizeLf()
        val id = extractJsonString(manifestText, "id")
            ?: throw GradleException("Built-in extension ${dir.name}: missing \"id\" in manifest.json")
        if (!id.startsWith("app.revera.builtin.")) {
            throw GradleException("Built-in extension ${dir.name}: expected reserved id starting with app.revera.builtin., got $id")
        }

        val files = collectExtensionFiles(dir, manifestText)
        val payload = buildDeterministicZip(files)
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(payload)
            sign()
        }
        val signed = buildDeterministicZip(
            sortedMapOf(
                "payload.zip" to payload,
                "publisher.sig" to sig,
            ),
        )
        if (signed.size > MAX_PACKAGE_BYTES) {
            throw GradleException("Built-in extension ${dir.name}: package exceeds 2 MiB (${signed.size} bytes)")
        }
        val target = File(out, "${dir.name}.zip")
        target.writeBytes(signed)
        return PackagedExtension(id = id, targetName = target.name, sizeBytes = signed.size)
    }

    fun loadEcPrivateKey(file: File): PrivateKey {
        val pem = file.readText(StandardCharsets.UTF_8)
        val cleaned = pem
            .replace(Regex("-----BEGIN [^-]+-----"), "")
            .replace(Regex("-----END [^-]+-----"), "")
            .replace(Regex("\\s+"), "")
        val der = Base64.getDecoder().decode(cleaned)
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der))
        if (key !is ECPrivateKey) {
            throw GradleException("Expected an EC P-256 PKCS#8 private key in ${file.absolutePath}")
        }
        return key
    }

    private fun collectExtensionFiles(dir: File, manifestText: String): Map<String, ByteArray> {
        val mainName = extractJsonString(manifestText, "main") ?: "main.js"
        val iconName = extractJsonString(manifestText, "icon")
        val names = linkedSetOf("manifest.json", mainName, "LICENSE")
        if (!iconName.isNullOrBlank()) names += iconName
        if (names.any { File(it).name != it }) {
            throw GradleException("Built-in extension ${dir.name}: only root-level files are allowed ($names)")
        }

        val files = sortedMapOf<String, ByteArray>()
        for (name in names) {
            val f = File(dir, name)
            if (!f.isFile) throw GradleException("Built-in extension ${dir.name}: missing $name")
            files[name] = if (name.endsWith(".png")) {
                f.readBytes()
            } else {
                f.readText(StandardCharsets.UTF_8).normalizeLf().toByteArray(StandardCharsets.UTF_8)
            }
        }
        return files
    }

    private fun String.normalizeLf(): String = replace("\r\n", "\n").replace("\r", "\n")

    private fun extractJsonString(json: String, key: String): String? {
        val regex = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
        return regex.find(json)?.groupValues?.get(1)?.replace("\\\"", "\"")?.replace("\\\\", "\\")
    }

    private fun buildDeterministicZip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.setLevel(Deflater.DEFAULT_COMPRESSION)
            for ((name, body) in entries.toSortedMap()) {
                val entry = ZipEntry(name).apply { time = FIXED_ZIP_ENTRY_TIME_MS }
                z.putNextEntry(entry)
                z.write(body)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
