/* SPDX-License-Identifier: GPL-3.0-only */
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.util.Properties

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

val appFontsDir = rootProject.layout.projectDirectory.dir("app/src/main/res/font")
val nativeResourcesDir = layout.projectDirectory.dir("resources")
val rawVersion = (rootProject.extra["reveraVersionName"] as String)
val desktopPackageVersion = rawVersion.substringBefore('-')
    .split('.')
    .mapNotNull { it.trim().toIntOrNull() }
    .let { parts ->
        when {
            parts.isEmpty() -> "1.1.0"
            parts.size == 1 -> "${parts[0]}.0.0"
            parts.size == 2 -> "${parts[0]}.${parts[1]}.0"
            else -> "${parts[0]}.${parts[1]}.${parts[2]}"
        }
    }
val generatedVersionDir = layout.buildDirectory.dir("generated/revera-version")
val generatedKeyConfigDir = layout.buildDirectory.dir("generated/revera-keys")

val keyServerUrlProp = (findProperty("reveraKeyServerUrl") as String?) ?: System.getenv("REVERA_KEY_SERVER_URL") ?: "https://keys.caruno.wtf"
val keyPublicKeyProp = (findProperty("reveraKeyPublicKey") as String?)
    ?: System.getenv("REVERA_KEY_PUBLIC_KEY")
    ?: "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEs1YWdnbmzDRHdGynsFzdYzSwCpGs8kCWKpFJ/ofmFJnkYI6wMCBZSySWzahreAs58AYiwn7brPttd79drGCyGg=="
val yotoLinkUrlProp = (findProperty("reveraYotoLinkUrl") as String?) ?: System.getenv("REVERA_YOTO_LINK_URL") ?: "https://t.me/reveranebot?start=TTATX8"
val keyRequiredProp = (findProperty("reveraKeyRequired") as String?)
    ?: System.getenv("REVERA_KEY_REQUIRED")
    ?: "true"

val generateDesktopVersionFile = tasks.register("generateDesktopVersionFile") {
    val outDir = generatedVersionDir
    val versionStr = rawVersion
    val pkgVersionStr = desktopPackageVersion
    inputs.property("version", versionStr)
    inputs.property("packageVersion", pkgVersionStr)
    outputs.dir(outDir)
    doLast {
        val dir = outDir.get().asFile
        dir.mkdirs()
        dir.resolve("revera-version.properties").writeText(
            "version=$versionStr\npackageVersion=$pkgVersionStr\n",
            Charsets.UTF_8,
        )
    }
}

val generateDesktopKeyConfigFile = tasks.register("generateDesktopKeyConfigFile") {
    val outDir = generatedKeyConfigDir
    val serverUrl = keyServerUrlProp.trim()
    val publicKey = keyPublicKeyProp.trim()
    val yotoLink = yotoLinkUrlProp.trim()
    val required = keyRequiredProp.trim()
    inputs.property("serverUrl", serverUrl)
    inputs.property("publicKey", publicKey)
    inputs.property("yotoLinkUrl", yotoLink)
    inputs.property("required", required)
    outputs.dir(outDir)
    doLast {
        val dir = outDir.get().asFile
        dir.mkdirs()
        val props = Properties().apply {
            setProperty("serverUrl", serverUrl)
            setProperty("publicKey", publicKey)
            setProperty("yotoLinkUrl", yotoLink)
            setProperty("required", required)
        }
        dir.resolve("revera-keys.properties").outputStream().use { out ->
            props.store(out, null)
        }
    }
}

tasks.processResources {
    dependsOn(generateDesktopVersionFile, generateDesktopKeyConfigFile)
    from(generatedVersionDir)
    from(generatedKeyConfigDir)
    from(appFontsDir) {
        include("*.ttf")
        into("fonts")
    }
}

dependencies {
    implementation(project(":desktop-core"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.runtime:runtime:1.12.2")
    implementation("org.jetbrains.compose.foundation:foundation:1.12.2")
    implementation("org.jetbrains.compose.ui:ui:1.12.2")
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation(libs.coroutines.swing)
    implementation("com.google.zxing:core:3.5.3")

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.coroutines.test)
    testRuntimeOnly(libs.junit.launcher)
}

compose.desktop {
    application {
        mainClass = "app.revera.desktop.MainKt"
        jvmArgs(
            "-Dfile.encoding=UTF-8",
            "-Dsun.java2d.uiScale.enabled=true",
            "-Xms48m",
            "-Xmx256m",
            "-XX:SoftMaxHeapSize=160m",
            "-XX:+UseG1GC",
            "-XX:MaxGCPauseMillis=25",
            "-XX:G1PeriodicGCInterval=30000",
            "-XX:+G1PeriodicGCInvokesConcurrent",
            "-XX:MinHeapFreeRatio=10",
            "-XX:MaxHeapFreeRatio=25",
            "-XX:-ShrinkHeapInSteps",
            "-XX:+UseStringDeduplication",
            "-XX:MaxMetaspaceSize=160m",
            "-Xss512k",
        )
        nativeDistributions {
            targetFormats(
                TargetFormat.Msi,
                TargetFormat.Exe,
                TargetFormat.Deb,
                TargetFormat.AppImage,
            )
            packageName = "Revera"
            packageVersion = desktopPackageVersion
            description = "Revera desktop music client"
            vendor = "Revera"
            copyright = "GPL-3.0-only"
            licenseFile.set(rootProject.file("../LICENSE"))
            if (nativeResourcesDir.asFile.isDirectory) {
                appResourcesRootDir.set(nativeResourcesDir)
            }
            modules(
                "java.desktop",
                "java.logging",
                "java.naming",
                "java.net.http",
                "java.sql",
                "java.xml",
                "jdk.crypto.ec",
                "jdk.unsupported",
            )
            windows {
                menuGroup = "Revera"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "78F89C3C-4E12-4F55-97E4-6620C6AC2E91"
                val winIcon = project.file("packaging/icons/revera.ico")
                if (winIcon.isFile) {
                    iconFile.set(winIcon)
                }
            }
            linux {
                packageName = "revera-desktop"
                debMaintainer = "Revera Contributors"
                menuGroup = "AudioVideo;Audio;Player;"
                appCategory = "AudioVideo"
                val linuxIcon = project.file("packaging/icons/revera.png")
                if (linuxIcon.isFile) {
                    iconFile.set(linuxIcon)
                }
            }
        }
    }
}

val screenshotDirProp = providers.systemProperty("revera.screenshot.dir")
tasks.test {
    useJUnitPlatform()
    screenshotDirProp.orNull?.takeIf { it.isNotBlank() }?.let { dir ->
        systemProperty("revera.screenshot.dir", dir)
    }
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
