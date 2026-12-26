import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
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

/**
 * Deterministically packages and ECDSA P-256 signs every built-in extension under
 * `base/builtin-extensions/lyrics/` and `base/builtin-extensions/providers/` into
 * `base/app/src/main/assets/builtin-extensions/<dirName>.zip`, matching `sign_builtin.py`.
 *
 * When no private key is available (e.g. external PR builds), signing is skipped cleanly
 * and the committed `.zip` archives are left untouched.
 */
abstract class PackageBuiltinExtensionsTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val builtinRoot: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Input
    @get:Optional
    abstract val privateKeyPath: Property<String>

    @TaskAction
    fun run() {
        val keyPath = privateKeyPath.orNull?.takeIf { it.isNotBlank() }
        val keyFile = keyPath?.let(::File)?.takeIf { it.isFile }
        if (keyFile == null) {
            logger.lifecycle("packageBuiltinExtensions: no private key found (${keyPath ?: "unset"}); keeping existing signed archives.")
            return
        }
        val privateKey = loadEcPrivateKey(keyFile)
        val root = builtinRoot.get().asFile
        val out = outputDir.get().asFile.apply { mkdirs() }

        val groups = listOf("lyrics", "providers")
        var count = 0
        for (group in groups) {
            val groupDir = File(root, group)
            if (!groupDir.isDirectory) continue
            val extDirs = groupDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
            for (dir in extDirs) {
                val manifestFile = File(dir, "manifest.json")
                if (!manifestFile.isFile) continue
                val manifestText = manifestFile.readText(StandardCharsets.UTF_8).normalizeLf()
                val id = extractJsonString(manifestText, "id")
                    ?: throw GradleException("Built-in extension ${dir.name}: missing \"id\" in manifest.json")
                if (!id.startsWith("app.revera.builtin.")) {
                    throw GradleException("Built-in extension ${dir.name}: expected reserved id starting with app.revera.builtin., got $id")
                }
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
                    val bytes = if (name.endsWith(".png")) {
                        f.readBytes()
                    } else {
                        f.readText(StandardCharsets.UTF_8).normalizeLf().toByteArray(StandardCharsets.UTF_8)
                    }
                    files[name] = bytes
                }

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
                if (signed.size > 2 * 1024 * 1024) {
                    throw GradleException("Built-in extension ${dir.name}: package exceeds 2 MiB (${signed.size} bytes)")
                }
                val target = File(out, "${dir.name}.zip")
                target.writeBytes(signed)
                count++
                logger.lifecycle("Signed $id -> ${target.name} (${signed.size} bytes)")
            }
        }
        logger.lifecycle("packageBuiltinExtensions: packaged $count built-in extensions.")
    }

    private fun String.normalizeLf(): String = replace("\r\n", "\n").replace("\r", "\n")

    private fun extractJsonString(json: String, key: String): String? {
        val regex = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
        return regex.find(json)?.groupValues?.get(1)?.replace("\\\"", "\"")?.replace("\\\\", "\\")
    }

    private fun loadEcPrivateKey(file: File): PrivateKey {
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

    private fun buildDeterministicZip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.setLevel(Deflater.DEFAULT_COMPRESSION)
            for ((name, body) in entries.toSortedMap()) {
                val entry = ZipEntry(name).apply {
                    // Fixed timestamp: 1980-01-01 00:00:00 UTC (matches sign_builtin.py)
                    time = 315532800000L
                }
                z.putNextEntry(entry)
                z.write(body)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
