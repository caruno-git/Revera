import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@CacheableTask
abstract class BuildInvariantTask : DefaultTask() {

    @get:Input abstract val moduleName: Property<String>
    @get:Input abstract val actualApplicationId: Property<String>
    @get:Input abstract val expectedApplicationId: Property<String>
    @get:InputFile @get:Optional @get:PathSensitive(PathSensitivity.RELATIVE) abstract val defaultStringsXml: RegularFileProperty
    @get:Input abstract val repoRootPath: Property<String>
    @get:OutputFile abstract val reportFile: RegularFileProperty

    private val strayRootPatterns = listOf(
        Regex("""^.*-202\d-\d{2}-\d{2}.*\.md$""", RegexOption.IGNORE_CASE),
        Regex("""^(SUMMARY|REPORT|NOTES|PLAN|AUDIT|SCRATCH|TODO)\.md$""", RegexOption.IGNORE_CASE),
        Regex("""^.*\.(bak|orig|tmp)$""", RegexOption.IGNORE_CASE),
    )

    private val cyrillicRegex = Regex("""[\u0400-\u04FF]""")

    @TaskAction
    fun verify() {
        val violations = mutableListOf<String>()
        val mod = moduleName.get()
        val actualId = actualApplicationId.get()
        val expectedId = expectedApplicationId.get()

        if (actualId != expectedId) {
            violations += ":$mod applicationId is '$actualId', must be '$expectedId' (changing applicationId breaks in-app updates)"
        }

        val stringsFile = defaultStringsXml.orNull?.asFile
        if (stringsFile != null && stringsFile.isFile) {
            checkStringsXml(stringsFile, violations)
        }

        val repoRoot = File(repoRootPath.get())
        if (repoRoot.isDirectory) {
            checkStrayRootFiles(repoRoot, violations)
        }

        writeReportOrThrow(mod, actualId, violations)
    }

    private fun checkStringsXml(stringsFile: File, violations: MutableList<String>) {
        val raw = stringsFile.readText(Charsets.UTF_8)
        if (cyrillicRegex.containsMatchIn(raw)) {
            violations += "${stringsFile.name}: default values/strings.xml must be English only (found Cyrillic characters)"
        }
        try {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(stringsFile)
            val nodes = doc.getElementsByTagName("string")
            val seen = HashSet<String>(nodes.length)
            for (i in 0 until nodes.length) {
                val elem = nodes.item(i)
                val nameAttr = elem.attributes?.getNamedItem("name")?.nodeValue?.trim().orEmpty()
                if (nameAttr.isEmpty()) {
                    violations += "${stringsFile.name}: <string> element missing non-empty name attribute"
                } else if (!seen.add(nameAttr)) {
                    violations += "${stringsFile.name}: duplicate <string name=\"$nameAttr\"> entry"
                }
            }
        } catch (e: Exception) {
            violations += "${stringsFile.name}: invalid XML (${e.message})"
        }
    }

    private fun checkStrayRootFiles(repoRoot: File, violations: MutableList<String>) {
        repoRoot.listFiles()?.filter { it.isFile }?.forEach { file ->
            if (strayRootPatterns.any { it.matches(file.name) }) {
                violations += "Repository root contains stray file '${file.name}' (violates AGENTS.md housekeeping rules)"
            }
        }
    }

    private fun writeReportOrThrow(mod: String, actualId: String, violations: List<String>) {
        val out = reportFile.get().asFile
        out.parentFile?.mkdirs()
        if (violations.isEmpty()) {
            out.writeText("OK: :$mod invariants verified (applicationId=$actualId)\n", Charsets.UTF_8)
        } else {
            val report = buildString {
                appendLine("BuildInvariantTask FAILED for :$mod (${violations.size} violation(s)):")
                violations.forEach { appendLine("  - $it") }
            }
            out.writeText(report, Charsets.UTF_8)
            throw GradleException(report)
        }
    }
}
