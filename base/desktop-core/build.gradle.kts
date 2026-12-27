/* SPDX-License-Identifier: GPL-3.0-only */
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

val appAssetsDir = rootProject.layout.projectDirectory.dir("app/src/main/assets")

tasks.processResources {
    mustRunAfter(":app:packageBuiltinExtensions")
    from(appAssetsDir.dir("builtin-extensions")) {
        into("builtin-extensions")
    }
    from(appAssetsDir.dir("autoeq")) {
        into("autoeq")
    }
}

dependencies {
    api(project(":api"))
    api(project(":api-web"))
    api(project(":api-spotify"))
    api(project(":api-ytmusic"))
    api(project(":catalog"))
    api(project(":extensions"))
    api(project(":automix"))
    api(project(":engine"))
    api(project(":pass"))
    implementation(project(":host-cdp"))

    api(libs.coroutines.core)
    api(libs.serialization.json)
    api(libs.okhttp)
    implementation(libs.okhttp.brotli)
    implementation(libs.okhttp.zstd)
    implementation("com.google.zxing:core:3.5.3")

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.coroutines.test)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
