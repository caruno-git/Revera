import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.util.TreeMap

abstract class GenerateSlopBaselineTask : DefaultTask() {

    @get:Input
    abstract val rootDirPath: Property<String>

    @get:Input
    abstract val moduleNames: ListProperty<String>

    @get:OutputFile
    abstract val baselineFile: RegularFileProperty

    @TaskAction
    fun generate() {
        val rootDir = File(rootDirPath.get())
        val rootPrefix = SlopGuardEngine.normalizeRootPrefix(rootDir)
        val entries = TreeMap<String, Int>()

        for (mod in moduleNames.get().sorted()) {
            val modDir = File(rootDir, mod)
            if (!modDir.isDirectory) continue
            val activeRules = SlopGuardEngine.rulesForModule(mod)
            val srcRoots = listOf(
                File(modDir, "src/main"),
                File(modDir, "src/commonMain"),
                File(modDir, "src/jvmMain"),
                File(modDir, "src/androidMain"),
            ).filter { it.isDirectory }

            val ktFiles = srcRoots.flatMap { dir ->
                dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
            }.sortedBy { it.path }

            for (file in ktFiles) {
                val scan = SlopGuardEngine.scanFile(file, rootPrefix, activeRules)
                if (scan.lineCount > SlopGuardEngine.MAX_NEW_FILE_LINES) {
                    entries["${scan.relPath}|FILE_MAX_LINES"] = scan.lineCount + SlopGuardEngine.LEGACY_FILE_SLACK_LINES
                }
                for ((ruleId, hits) in scan.ratchetedHits) {
                    entries["${scan.relPath}|$ruleId"] = hits.size
                }
            }
        }

        val out = baselineFile.get().asFile
        out.parentFile?.mkdirs()
        out.writeText(
            buildString {
                entries.forEach { (k, v) -> appendLine("$k=$v") }
            },
            Charsets.UTF_8,
        )
        logger.lifecycle("Wrote ${entries.size} baseline entries to ${out.absolutePath}")
    }
}
