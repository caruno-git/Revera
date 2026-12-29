import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

@CacheableTask
abstract class SlopGuardTask : DefaultTask() {

    @get:Input
    abstract val moduleName: Property<String>

    @get:Input
    abstract val rootDirPath: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceFiles: ConfigurableFileCollection

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val baselineFile: RegularFileProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val mod = moduleName.get()
        val rootPrefix = SlopGuardEngine.normalizeRootPrefix(File(rootDirPath.get()))
        val baseline = SlopGuardEngine.loadBaseline(baselineFile.orNull?.asFile)
        val activeRules = SlopGuardEngine.rulesForModule(mod)
        val rulesById = activeRules.associateBy { it.id }

        val violations = mutableListOf<String>()
        val ktFiles = sourceFiles.files
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }

        for (file in ktFiles) {
            val result = SlopGuardEngine.scanFile(file, rootPrefix, activeRules)
            violations += result.hardViolations

            val lineLimitKey = "${result.relPath}|FILE_MAX_LINES"
            val allowedLines = baseline[lineLimitKey] ?: SlopGuardEngine.MAX_NEW_FILE_LINES
            if (result.lineCount > allowedLines) {
                violations += "${result.relPath}:1 [FILE_MAX_LINES] File has ${result.lineCount} lines (limit: $allowedLines). Split responsibilities instead of creating monoliths."
            }

            for ((ruleId, hitLines) in result.ratchetedHits) {
                val key = "${result.relPath}|$ruleId"
                val allowed = baseline[key] ?: 0
                if (hitLines.size > allowed) {
                    val rule = rulesById.getValue(ruleId)
                    val sampleLines = hitLines.distinct().take(5).joinToString(", ")
                    violations += "${result.relPath}:${hitLines.first()} [$ruleId] Count ${hitLines.size} exceeds baseline $allowed (lines: $sampleLines). ${rule.message}"
                }
            }
        }

        val out = reportFile.get().asFile
        out.parentFile?.mkdirs()
        if (violations.isEmpty()) {
            out.writeText("OK: :$mod (${ktFiles.size} files checked)\n", Charsets.UTF_8)
        } else {
            val report = buildString {
                appendLine("SlopGuard FAILED for :$mod (${violations.size} violation(s)):")
                violations.forEach { appendLine("  - $it") }
            }
            out.writeText(report, Charsets.UTF_8)
            throw GradleException(report)
        }
    }
}
