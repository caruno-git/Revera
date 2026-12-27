import java.io.File
import java.util.Properties
import java.util.TreeMap

object SlopGuardEngine {

    const val MAX_NEW_FILE_LINES = 600
    const val LEGACY_FILE_SLACK_LINES = 20

    data class Rule(
        val id: String,
        val regex: Regex,
        val message: String,
        val ratcheted: Boolean = false,
        val skipCli: Boolean = false,
        val onlyAndroid: Boolean = false,
        val onlyPureJvm: Boolean = false,
        val onlyDesktopCompose: Boolean = false,
        val skipCdp: Boolean = false,
        val ignoreComments: Boolean = false,
    )

    val pureJvmModules = setOf(
        "api",
        "catalog",
        "automix",
        "extensions",
        "extensions-cli",
        "api-spotify",
        "api-web",
        "api-ytmusic",
        "host-cdp",
        "engine",
        "pass",
        "desktop-core",
    )

    val desktopComposeModules = setOf(
        "desktop",
    )

    val androidModules = setOf(
        "app",
        "wear",
        "host-android",
        "engine-android",
    )

    val cliModules = setOf("extensions-cli")
    val cdpModules = setOf("host-cdp", "extensions-cli")

    val allRules = listOf(
        Rule(
            id = "TODO_CALL",
            regex = Regex("""\bTODO\s*\("""),
            message = "Stub TODO() call is forbidden in production sources",
            ignoreComments = true,
        ),
        Rule(
            id = "NOT_IMPLEMENTED",
            regex = Regex("""\bNotImplementedError\b"""),
            message = "NotImplementedError is forbidden in production sources",
            ignoreComments = true,
        ),
        Rule(
            id = "GLOBAL_SCOPE",
            regex = Regex("""\bGlobalScope\b"""),
            message = "GlobalScope leaks coroutines; use a structured CoroutineScope",
            ignoreComments = true,
        ),
        Rule(
            id = "PRINT_STACK_TRACE",
            regex = Regex("""\.printStackTrace\s*\("""),
            message = "Raw printStackTrace() is forbidden; use structured logging",
            ignoreComments = true,
        ),
        Rule(
            id = "SUPPRESS_ALL",
            regex = Regex("""@Suppress\s*\([^)]*"ALL""""),
            message = "@Suppress(\"ALL\") is forbidden",
            ignoreComments = true,
        ),
        Rule(
            id = "FIXME_HACK_XXX",
            regex = Regex("""\b(FIXME|HACK|XXX)\b"""),
            message = "Deferred marker (FIXME/HACK/XXX) is forbidden",
        ),
        Rule(
            id = "SLOP_COMMENT",
            regex = Regex("""(?i)//\s*(\.\.\.\s*existing|rest of\b|placeholder\b|stub\b|implement\b|your code here|add logic here)"""),
            message = "Placeholder or truncated AI comment is forbidden",
        ),
        Rule(
            id = "AI_PHRASE",
            regex = Regex("""(?i)\b(as an ai|sure,\s*here|certainly!|lorem ipsum|fooBar|dummyData)\b"""),
            message = "AI filler prose or dummy placeholder identifier is forbidden",
        ),
        Rule(
            id = "LAUNCHED_EFFECT_BOOL",
            regex = Regex("""\bLaunchedEffect\s*\(\s*(true|false)\s*\)"""),
            message = "Use LaunchedEffect(Unit) or a real key instead of a boolean literal",
            ignoreComments = true,
        ),
        Rule(
            id = "CYRILLIC_IN_CODE",
            regex = Regex("""[\u0400-\u04FF]"""),
            message = "Code and comments must be in English (CONTRIBUTING.md)",
        ),
        Rule(
            id = "NON_ASCII_IDENTIFIER",
            regex = Regex("""^\s*(?:(?:public|private|internal|protected|open|final|abstract|override|suspend|inline|tailrec|operator|infix|external|data|sealed|enum|value|inner|const|lateinit)\s+)*(fun|class|val|var|object|interface)\s+[^\x00-\x7F]"""),
            message = "Non-ASCII declaration identifier is forbidden",
            ignoreComments = true,
        ),
        Rule(
            id = "SECRET_LEAK",
            regex = Regex("""(AIza[0-9A-Za-z_-]{35}|ghp_[0-9A-Za-z]{36}|gho_[0-9A-Za-z]{36}|sk-[0-9A-Za-z]{20,}|-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----)"""),
            message = "Hardcoded secret or private key detected",
        ),
        Rule(
            id = "SIMPLE_DATE_FORMAT_NO_LOCALE",
            regex = Regex("""\bSimpleDateFormat\s*\(\s*"[^"]*"\s*\)"""),
            message = "SimpleDateFormat must specify an explicit Locale",
            ignoreComments = true,
        ),
        Rule(
            id = "PURE_JVM_ANDROID_IMPORT",
            regex = Regex("""^\s*import\s+android(x)?\."""),
            message = "Pure JVM/KMP module must not import android.* or androidx.*",
            onlyPureJvm = true,
            ignoreComments = true,
        ),
        Rule(
            id = "DESKTOP_ANDROID_IMPORT",
            regex = Regex("""^\s*import\s+(?:android\.|androidx\.(?!compose\.))"""),
            message = "Desktop Compose module must not import android.* or non-Compose androidx.*",
            onlyDesktopCompose = true,
            ignoreComments = true,
        ),
        Rule(
            id = "FORCE_UNWRAP",
            regex = Regex("""!!"""),
            message = "New force non-null assertion (!!) is forbidden; handle null safely",
            ratcheted = true,
            ignoreComments = true,
        ),
        Rule(
            id = "SUPPRESS_ANNOTATION",
            regex = Regex("""@Suppress\s*\("""),
            message = "New @Suppress(...) is forbidden; fix the underlying warning",
            ratcheted = true,
            ignoreComments = true,
        ),
        Rule(
            id = "EMPTY_CATCH",
            regex = Regex("""catch\s*\([^)]*\)\s*\{\s*\}"""),
            message = "Empty catch block swallows errors silently",
            ratcheted = true,
            ignoreComments = true,
        ),
        Rule(
            id = "CATCH_THROWABLE",
            regex = Regex("""catch\s*\(\s*[_a-zA-Z]\w*\s*:\s*Throwable\s*\)"""),
            message = "Broad catch(Throwable) can swallow CancellationException/Error; catch specific Exception types",
            ratcheted = true,
            ignoreComments = true,
        ),
        Rule(
            id = "PRINTLN",
            regex = Regex("""\bprint(ln)?\s*\("""),
            message = "stdout print/println is forbidden outside CLI modules",
            ratcheted = true,
            skipCli = true,
            ignoreComments = true,
        ),
        Rule(
            id = "SYSTEM_EXIT",
            regex = Regex("""\b(System\.exit|exitProcess)\s*\("""),
            message = "Process termination (System.exit/exitProcess) is forbidden outside CLI modules",
            ratcheted = true,
            skipCli = true,
            ignoreComments = true,
        ),
        Rule(
            id = "THREAD_SLEEP",
            regex = Regex("""\bThread\.sleep\s*\("""),
            message = "Blocking Thread.sleep() is forbidden; use coroutine delay()",
            ratcheted = true,
            ignoreComments = true,
        ),
        Rule(
            id = "RUN_BLOCKING_ANDROID",
            regex = Regex("""\brunBlocking\b"""),
            message = "New runBlocking in Android modules risks ANRs; use structured coroutines",
            ratcheted = true,
            onlyAndroid = true,
            ignoreComments = true,
        ),
        Rule(
            id = "WILDCARD_IMPORT",
            regex = Regex("""^\s*import\s+.+\.\*\s*$"""),
            message = "Wildcard imports are forbidden; import symbols explicitly",
            ratcheted = true,
            ignoreComments = true,
        ),
        Rule(
            id = "HARDCODED_LOCALHOST",
            regex = Regex("""http://(localhost|127\.0\.0\.1)"""),
            message = "Hardcoded loopback HTTP URL is forbidden outside CDP/tests",
            ratcheted = true,
            skipCdp = true,
            ignoreComments = true,
        ),
    )

    fun rulesForModule(moduleName: String): List<Rule> {
        val isPureJvm = moduleName in pureJvmModules
        val isDesktopCompose = moduleName in desktopComposeModules
        val isCli = moduleName in cliModules
        val isAndroid = moduleName in androidModules
        val isCdp = moduleName in cdpModules
        return allRules.filter { r ->
            (!r.skipCli || !isCli) &&
                (!r.onlyAndroid || isAndroid) &&
                (!r.onlyPureJvm || isPureJvm) &&
                (!r.onlyDesktopCompose || isDesktopCompose) &&
                (!r.skipCdp || !isCdp)
        }
    }

    fun normalizeRootPrefix(rootDir: File): String =
        rootDir.canonicalPath.replace('\\', '/').trimEnd('/') + "/"

    fun loadBaseline(file: File?): Map<String, Int> {
        if (file == null || !file.isFile) return emptyMap()
        val props = Properties()
        file.inputStream().use { props.load(it) }
        val result = HashMap<String, Int>(props.size)
        for ((k, v) in props) {
            result[k.toString()] = v.toString().trim().toIntOrNull() ?: 0
        }
        return result
    }

    private fun stripLineComment(line: String): String {
        var inString = false
        var escaped = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (escaped) {
                escaped = false
                i++
                continue
            }
            if (inString) {
                if (c == '\\') escaped = true
                else if (c == '"') inString = false
                i++
                continue
            }
            if (c == '"') {
                inString = true
                i++
                continue
            }
            if (c == '/' && i + 1 < line.length && line[i + 1] == '/') {
                return line.substring(0, i)
            }
            i++
        }
        return line
    }

    private fun stripBlockAndLineComments(rawLine: String, inBlockComment: Boolean): Pair<String, Boolean> {
        if (inBlockComment) {
            val endIdx = rawLine.indexOf("*/")
            return if (endIdx >= 0) stripLineComment(rawLine.substring(endIdx + 2)) to false else "" to true
        }
        val startIdx = rawLine.indexOf("/*")
        val slIdx = rawLine.indexOf("//")
        if (startIdx >= 0 && (slIdx < 0 || startIdx < slIdx)) {
            val endIdx = rawLine.indexOf("*/", startIdx + 2)
            return if (endIdx >= 0) {
                stripLineComment(rawLine.substring(0, startIdx) + " " + rawLine.substring(endIdx + 2)) to false
            } else {
                rawLine.substring(0, startIdx) to true
            }
        }
        return stripLineComment(rawLine) to false
    }

    data class FileScanResult(
        val relPath: String,
        val lineCount: Int,
        val hardViolations: List<String>,
        val ratchetedHits: Map<String, List<Int>>,
    )

    fun scanFile(file: File, rootPrefix: String, activeRules: List<Rule>): FileScanResult {
        val relPath = file.canonicalPath.replace('\\', '/').removePrefix(rootPrefix)
        val lines = file.readLines(Charsets.UTF_8)
        val hardViolations = mutableListOf<String>()
        val ratchetedHits = TreeMap<String, MutableList<Int>>()
        var inBlockComment = false

        for ((idx, rawLine) in lines.withIndex()) {
            val lineNo = idx + 1
            val (codeOnly, nextBlockComment) = stripBlockAndLineComments(rawLine, inBlockComment)
            inBlockComment = nextBlockComment

            for (rule in activeRules) {
                val target = if (rule.ignoreComments) codeOnly else rawLine
                if (target.isEmpty() && rule.ignoreComments) continue
                if (rule.id == "SLOP_COMMENT" && !rawLine.contains("//")) continue
                val matches = rule.regex.findAll(target).count()
                if (matches > 0) {
                    if (!rule.ratcheted) {
                        hardViolations += "$relPath:$lineNo [${rule.id}] ${rule.message}"
                    } else {
                        val list = ratchetedHits.getOrPut(rule.id) { mutableListOf() }
                        repeat(matches) { list += lineNo }
                    }
                }
            }
        }

        return FileScanResult(relPath, lines.size, hardViolations, ratchetedHits)
    }
}
