plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.graalvm.native)
    application
}

group = "com.jitunicornfx"
version = "0.2.0"

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(25)
}

dependencies {
    implementation(libs.clikt)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
    testImplementation(libs.kotest.property)
}

// Bake the version into the binary so the release check can compare against it.
val generateBuildInfo = tasks.register("generateBuildInfo") {
    val outDir = layout.buildDirectory.dir("generated/buildinfo")
    val ver = project.version.toString()
    inputs.property("version", ver)
    outputs.dir(outDir)
    doLast {
        val file = outDir.get().file("com/jitunicornfx/thurin/BuildInfo.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            |package com.jitunicornfx.thurin
            |
            |object BuildInfo {
            |    const val VERSION = "$ver"
            |    const val REPOSITORY = "jitunicornfx/thurin"
            |}
            |""".trimMargin()
        )
    }
}

kotlin.sourceSets.main {
    kotlin.srcDir(generateBuildInfo)
}

application {
    mainClass.set("com.jitunicornfx.thurin.MainKt")
    applicationName = "thurin"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    environment("THURIN_NO_UPDATE_CHECK", "1")
    // Real OS keychain contract tests only run when explicitly requested.
    System.getenv("THURIN_IT_KEYCHAIN")?.let { environment("THURIN_IT_KEYCHAIN", it) }
}

graalvmNative {
    // Use the GraalVM pointed to by GRAALVM_HOME / JAVA_HOME instead of toolchain lookup.
    toolchainDetection.set(false)
    binaries {
        named("main") {
            imageName.set("thurin")
            mainClass.set("com.jitunicornfx.thurin.MainKt")
            buildArgs.addAll(
                "--no-fallback",
                "--enable-https",
                "--enable-native-access=ALL-UNNAMED",
                "-H:+UnlockExperimentalVMOptions",
                "-H:+ForeignAPISupport",
                "-H:-UnlockExperimentalVMOptions",
                // Run on any x86-64 / arm64 CPU, not just recent ones.
                "-march=compatibility",
                // A ceiling, not a reservation: .claude.json can grow to tens of megabytes.
                "-R:MaxHeapSize=512m",
            )
        }
    }
}
