import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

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
        val privateKey = BuiltinExtensionPackager.loadEcPrivateKey(keyFile)
        val root = builtinRoot.get().asFile
        val out = outputDir.get().asFile.apply { mkdirs() }

        val groups = listOf("lyrics", "providers")
        var count = 0
        for (group in groups) {
            val groupDir = File(root, group)
            if (!groupDir.isDirectory) continue
            val extDirs = groupDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
            for (dir in extDirs) {
                val packaged = BuiltinExtensionPackager.packageExtension(dir, out, privateKey) ?: continue
                count++
                logger.lifecycle("Signed ${packaged.id} -> ${packaged.targetName} (${packaged.sizeBytes} bytes)")
            }
        }
        logger.lifecycle("packageBuiltinExtensions: packaged $count built-in extensions.")
    }
}
