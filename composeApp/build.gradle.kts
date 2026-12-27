import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}
val telegramIdentitySource = layout.buildDirectory.dir("generated/telegramIdentity")
val generateTelegramIdentity by tasks.registering {
    outputs.dir(telegramIdentitySource)
    // This task reads narrowly scoped environment values only at execution time.
    // No credential input is put into a cache key; always replace previous generated output.
    outputs.upToDateWhen { false }
    doLast {
        val dir = telegramIdentitySource.get().asFile
        val file = dir.resolve("com/beykus/beygram/kmp/BuildTelegramAppIdentity.kt")
        file.delete()
        val literal = when (System.getenv("BEYGRAM_EMBED_TELEGRAM_APP_IDENTITY")) {
            null, "", "0" -> "null"
            "1" -> {
                val id = System.getenv("TELEGRAM_API_ID")?.takeIf { it.matches(Regex("[1-9][0-9]{0,9}")) }
                    ?.toIntOrNull()
                val hash = System.getenv("TELEGRAM_API_HASH")?.takeIf { it.matches(Regex("[0-9a-fA-F]{32}")) }
                check(id != null && id > 0 && hash != null) {
                    "Embedding requires a positive Telegram application ID and 32 hexadecimal characters."
                }
                "TelegramAppIdentity($id, \"$hash\")"
            }
            else -> error("BEYGRAM_EMBED_TELEGRAM_APP_IDENTITY must be 0 or 1.")
        }
        check(file.parentFile.mkdirs() || file.parentFile.isDirectory)
        file.writeText(
            "package com.beykus.beygram.kmp\n" +
                "internal fun embeddedTelegramIdentity(): TelegramAppIdentity? = $literal\n"
        )
    }
}
kotlin {
    jvmToolchain(21)
    android {
        namespace = "com.beykus.beygram.kmp.shared"
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 24
        compilerOptions.jvmTarget.set(JvmTarget.JVM_21)
    }
    jvm("desktop") { compilerOptions.jvmTarget.set(JvmTarget.JVM_21) }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "BeyGramKmp"
            isStatic = false
        }
    }
    sourceSets {
        commonMain { kotlin.srcDir(generateTelegramIdentity) }
        commonMain.dependencies {
            implementation(project(":design-ui"))
            implementation(project(":music-core"))
            implementation(project(":ghost-core"))
            implementation(libs.compose.material3)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material)
            implementation(libs.tdlib.kmp.client)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.datetime)
        }
        // The JVM-only serial TDLib transport uses the same monitored native lease
        // on Android and Desktop; compile the exact source in both targets without
        // altering the default iOS source-set hierarchy.
        androidMain { kotlin.srcDir("src/jvmSharedMain/kotlin") }
        androidMain.dependencies {
            implementation(libs.zxing.core)
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.lifecycle.runtime.compose)
            implementation(libs.ktor.client.cio)
        }
        val desktopMain by getting { kotlin.srcDir("src/jvmSharedMain/kotlin"); dependencies {
            implementation(libs.zxing.core)
            implementation(compose.desktop.currentOs)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.ktor.client.cio)
            implementation(libs.jna)
            implementation(libs.concentus)
            implementation(libs.jave.core)
            runtimeOnly(libs.slf4j.nop)
            // Bundle only this host's FFmpeg executable (JAVE resource jar); other OS builds get their own.
            val audioOs = System.getProperty("os.name").lowercase()
            val audioArch = System.getProperty("os.arch").lowercase()
            val audioNative = when {
                audioOs.contains("windows") && audioArch in setOf("amd64", "x86_64") -> "jave-nativebin-win64"
                audioOs.contains("windows") && audioArch == "aarch64" -> "jave-nativebin-win-arm64"
                audioOs.contains("linux") && audioArch in setOf("amd64", "x86_64") -> "jave-nativebin-linux64"
                audioOs.contains("linux") && audioArch == "aarch64" -> "jave-nativebin-linux-arm64"
                audioOs.contains("mac") && audioArch in setOf("amd64", "x86_64") -> "jave-nativebin-osx64"
                audioOs.contains("mac") && audioArch == "aarch64" -> "jave-nativebin-osxm1"
                else -> null
            }
            if (audioNative != null) runtimeOnly("ws.schild:$audioNative:${libs.versions.jave.get()}")
        } }
        val desktopTest by getting
        desktopTest.dependencies {
            implementation(libs.compose.ui.test.junit4)
            implementation(libs.ktor.client.mock)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
// XCUI runs against a separate offline simulator-only fixture. The opt-in is
// accepted only for the one Debug simulator framework link, never a device/release
// build or the normal simulator framework. No fixture source in those compilations.
if (providers.gradleProperty("beygramSimulatorUiTestFixture").orNull == "true") {
    check(gradle.startParameter.taskNames == listOf(":composeApp:linkDebugFrameworkIosSimulatorArm64")) {
        "Simulator workspace fixture may only be linked by the explicit Debug simulator framework task"
    }
    kotlin.sourceSets.getByName("iosSimulatorArm64Main").kotlin.srcDir(
        "src/iosSimulatorArm64Main/uiTestFixtures/kotlin",
    )
}

compose.desktop.application {
    mainClass = "com.beykus.beygram.kmp.MainKt"
    nativeDistributions {
        targetFormats(TargetFormat.Msi, TargetFormat.Deb)
        packageName = "BeyGram-KMP"
        windows { iconFile.set(project.file("src/desktopMain/resources/branding/beygram.ico")) }
        packageVersion = "0.1.0"
        // createDistributable makes the portable app image on the current host without building an MSI/DEB.
        modules("java.desktop", "java.logging", "java.net.http", "java.naming", "java.management", "jdk.unsupported", "jdk.crypto.ec")
    }
}

kotlin.sourceSets.getByName("desktopMain").dependencies {
    implementation(project(":update-core"))
    implementation(libs.commons.compress)
}

val desktopTestTask = tasks.named<Test>("desktopTest") {
    // Screenshot harnesses render PNG files and are run explicitly via desktopScreenshotTest.
    filter { excludeTestsMatching("*ScreenshotHarness*") }
}
tasks.register<Test>("desktopScreenshotTest") {
    group = "verification"
    description = "Runs desktop screenshot harnesses (Tg*ScreenshotHarness) separately from unit tests."
    dependsOn("desktopTestClasses")
    testClassesDirs = desktopTestTask.get().testClassesDirs
    classpath = desktopTestTask.get().classpath
    filter { includeTestsMatching("*ScreenshotHarness*") }
    reports {
        junitXml.outputLocation.set(layout.buildDirectory.dir("test-results/desktopScreenshotTest"))
        html.outputLocation.set(layout.buildDirectory.dir("reports/tests/desktopScreenshotTest"))
    }
    outputs.upToDateWhen { false }
    shouldRunAfter(desktopTestTask)
}

// Yandex Music build config: generated from environment variables into build/ (gitignored), never logged.
// Variables absent from the environment become empty strings, so the app still builds without them.
val yandexBuildConfigDir = layout.buildDirectory.dir("generated/yandex/kotlin")
val generateYandexBuildConfig = tasks.register("generateYandexBuildConfig") {
    val outputDir = yandexBuildConfigDir
    // Never put credential-derived values into cache keys or task history; always regenerate at execution time.
    outputs.dir(outputDir)
    outputs.upToDateWhen { false }
    doLast {
        fun escapeKotlin(value: String): String = buildString {
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '$' -> append("\\$")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) append("\\u").append(ch.code.toString(16).padStart(4, '0')) else append(ch)
                }
            }
        }
        val clientId = System.getenv("OAUTH_CLIENT_ID").orEmpty()
        val clientSecret = System.getenv("OAUTH_CLIENT_SECRET").orEmpty()
        val mp3Salt = System.getenv("MP3_SALT").orEmpty()
        val signKey = System.getenv("SIGN_KEY").orEmpty()
        val dir = outputDir.get().asFile.resolve("com/beykus/beygram/kmp")
        dir.mkdirs()
        dir.resolve("YandexBuildConfig.kt").writeText(
            """
            package com.beykus.beygram.kmp

            /** Generated from build environment variables; empty when unset. Never committed. */
            internal object YandexBuildConfig {
                const val OAUTH_CLIENT_ID: String = "${escapeKotlin(clientId)}"
                const val OAUTH_CLIENT_SECRET: String = "${escapeKotlin(clientSecret)}"
                const val MP3_SALT: String = "${escapeKotlin(mp3Salt)}"
                const val SIGN_KEY: String = "${escapeKotlin(signKey)}"
            }
            """.trimIndent() + "\n",
        )
    }
}
kotlin.sourceSets.getByName("commonMain").kotlin.srcDir(yandexBuildConfigDir)
tasks.configureEach {
    if (name.startsWith("compile")) dependsOn(generateYandexBuildConfig)
}
