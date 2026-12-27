import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.dsl.Lint
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmCompilerOptions
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

val gitCommit = providers.exec {
    workingDir(rootDir.parentFile)
    commandLine("git", "rev-parse", "--short=7", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.get().trim().ifEmpty { "unknown" }
extra["reveraVersionName"] = providers.gradleProperty("appVersionName").orElse("2.0-beta.1").get()
extra["reveraVersionCode"] = providers.gradleProperty("appVersionCode").orElse("200001").get().toInt()
extra["reveraGitCommit"] = gitCommit

val slopBaselineFile = layout.projectDirectory.file("config/slop-guard-baseline.properties")
val zeroWarningModules = setOf(
    "api",
    "api-spotify",
    "api-ytmusic",
    "catalog",
    "engine",
    "extensions",
    "extensions-cli",
    "pass",
    "api-web",
    "host-cdp",
    "desktop-core",
    "desktop",
)

val promotedKotlinErrorDiagnostics = listOf(
    "UNUSED_VARIABLE",
    "ASSIGNED_VALUE_IS_NEVER_READ",
    "UNREACHABLE_CODE",
    "CAST_NEVER_SUCCEEDS",
    "SENSELESS_COMPARISON",
    "SENSELESS_NULL_IN_WHEN",
    "USELESS_CAST",
    "USELESS_IS_CHECK",
    "USELESS_ELVIS",
    "REDUNDANT_ELSE_IN_WHEN",
    "INCOMPATIBLE_ENUM_COMPARISON",
    "UNUSED_EXPRESSION",
    "UNUSED_LAMBDA_EXPRESSION",
    "CAN_BE_VAL",
    "REDUNDANT_MODALITY_MODIFIER",
    "REDUNDANT_VISIBILITY_MODIFIER",
    "REDUNDANT_RETURN_UNIT_TYPE",
)

val fatalLintIssues = setOf(
    "MissingPermission",
    "HardcodedDebugMode",
    "TrustAllX509TrustManager",
    "BadHostnameVerifier",
    "SSLCertificateSocketFactoryGetInsecure",
    "WebViewClientOnReceivedSslError",
    "UnsafeProtectedBroadcastReceiver",
    "StopShip",
    "StringFormatInvalid",
    "StringFormatCount",
    "Recycle",
    "CommitTransaction",
    "HandlerLeak",
)

fun Lint.configureStrictLint() {
    abortOnError = true
    explainIssues = true
    checkReleaseBuilds = true
    fatal += fatalLintIssues
}

tasks.register<GenerateSlopBaselineTask>("updateSlopBaseline") {
    group = "verification"
    description = "Regenerates config/slop-guard-baseline.properties from current main sources."
    rootDirPath.set(rootProject.projectDir.absolutePath)
    moduleNames.set(subprojects.map { it.name })
    baselineFile.set(slopBaselineFile)
}

val slopGuardAll = tasks.register("slopGuardAll") {
    group = "verification"
    description = "Runs compile-time anti-slop and build invariant checks across all modules."
}

subprojects {
    val subName = name
    val isAutomixLab = providers.gradleProperty("automixLab").isPresent
    val expectedAppId = if (isAutomixLab) "app.revera.automixlab" else "app.revera.dev"

    val slopGuard = tasks.register<SlopGuardTask>("slopGuard") {
        group = "verification"
        description = "Enforces compile-time anti-slop rules on main Kotlin sources."
        moduleName.set(subName)
        rootDirPath.set(rootProject.projectDir.absolutePath)
        sourceFiles.from(
            fileTree(projectDir.resolve("src/main")) { include("**/*.kt") },
            fileTree(projectDir.resolve("src/commonMain")) { include("**/*.kt") },
            fileTree(projectDir.resolve("src/jvmMain")) { include("**/*.kt") },
            fileTree(projectDir.resolve("src/androidMain")) { include("**/*.kt") },
        )
        baselineFile.set(slopBaselineFile)
        reportFile.set(layout.buildDirectory.file("reports/slop-guard/$subName.txt"))
    }

    slopGuardAll.configure { dependsOn(slopGuard) }

    tasks.withType<KotlinCompilationTask<*>>().configureEach {
        dependsOn(slopGuard)
        compilerOptions {
            progressiveMode.set(true)
            if (subName in zeroWarningModules) {
                allWarningsAsErrors.set(true)
            }
            freeCompilerArgs.add("-Xconsistent-data-class-copy-visibility")
            promotedKotlinErrorDiagnostics.forEach { diag ->
                freeCompilerArgs.add("-Xwarning-level=$diag:error")
            }
            if (this is KotlinJvmCompilerOptions) {
                freeCompilerArgs.add("-Xjsr305=strict")
            }
        }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.compilerArgs.add("-Xlint:all,-processing,-serial,-deprecation")
    }

    tasks.matching { it.name == "check" }.configureEach {
        dependsOn(slopGuard)
    }

    pluginManager.withPlugin("com.android.application") {
        val appExt = extensions.getByType(ApplicationExtension::class.java)
        appExt.lint.configureStrictLint()

        val verifyInvariants = tasks.register<BuildInvariantTask>("verifyBuildInvariants") {
            group = "verification"
            description = "Verifies Revera applicationId, default strings.xml, and repo hygiene."
            moduleName.set(subName)
            actualApplicationId.set(provider { appExt.defaultConfig.applicationId.orEmpty() })
            expectedApplicationId.set(expectedAppId)
            val stringsXml = projectDir.resolve("src/main/res/values/strings.xml")
            if (stringsXml.isFile) {
                defaultStringsXml.set(stringsXml)
            }
            repoRootPath.set(rootProject.projectDir.parentFile.absolutePath)
            reportFile.set(layout.buildDirectory.file("reports/build-invariants/$subName.txt"))
        }

        slopGuardAll.configure { dependsOn(verifyInvariants) }
        tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
            dependsOn(verifyInvariants)
        }
    }

    pluginManager.withPlugin("com.android.library") {
        val libExt = extensions.getByType(LibraryExtension::class.java)
        libExt.lint.configureStrictLint()
    }
}
