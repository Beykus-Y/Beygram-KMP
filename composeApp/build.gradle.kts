import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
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
        commonMain.dependencies {
            implementation(project(":design-ui"))
            implementation(project(":music-core"))
            implementation("org.jetbrains.compose.material3:material3:1.13.0")
            implementation("org.jetbrains.compose.runtime:runtime:1.13.0")
            implementation("org.jetbrains.compose.foundation:foundation:1.13.0")
            implementation("org.jetbrains.compose.material:material:1.13.0")
            implementation("io.github.xephosbot:tdlib-kmp-client:1.8.71-1.0.0-alpha05")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        androidMain.dependencies { implementation("androidx.activity:activity-compose:1.12.4"); implementation("io.ktor:ktor-client-cio:3.3.3") }
        val desktopMain by getting { dependencies { implementation(compose.desktop.currentOs); implementation("io.ktor:ktor-client-cio:3.3.3"); implementation("net.java.dev.jna:jna:5.17.0") } }
        val desktopTest by getting
        desktopTest.dependencies { implementation("org.jetbrains.compose.ui:ui-test-junit4:1.13.0") }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
    }
}
compose.desktop.application {
    mainClass = "com.beykus.beygram.kmp.MainKt"
    nativeDistributions {
        targetFormats(TargetFormat.Msi)
        packageName = "BeyGram-KMP"
        packageVersion = "0.1.0"
        // createDistributable makes the portable app image without building an MSI or requiring WiX.
        modules("java.desktop", "java.logging", "java.net.http", "java.naming", "java.management", "jdk.unsupported", "jdk.crypto.ec")
    }
}

// Yandex Music build config: generated from environment variables into build/ (gitignored), never logged.
// Variables absent from the environment become empty strings, so the app still builds without them.
val yandexBuildConfigDir = layout.buildDirectory.dir("generated/yandex/kotlin")
val generateYandexBuildConfig = tasks.register("generateYandexBuildConfig") {
    val outputDir = yandexBuildConfigDir
    val clientId = providers.environmentVariable("OAUTH_CLIENT_ID").orElse("")
    val clientSecret = providers.environmentVariable("OAUTH_CLIENT_SECRET").orElse("")
    val mp3Salt = providers.environmentVariable("MP3_SALT").orElse("")
    val signKey = providers.environmentVariable("SIGN_KEY").orElse("")
    inputs.property("oauthClientId", clientId)
    inputs.property("oauthClientSecret", clientSecret)
    inputs.property("mp3Salt", mp3Salt)
    inputs.property("signKey", signKey)
    outputs.dir(outputDir)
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
        val dir = outputDir.get().asFile.resolve("com/beykus/beygram/kmp")
        dir.mkdirs()
        dir.resolve("YandexBuildConfig.kt").writeText(
            """
            package com.beykus.beygram.kmp

            /** Generated from build environment variables; empty when unset. Never committed. */
            internal object YandexBuildConfig {
                const val OAUTH_CLIENT_ID: String = "${escapeKotlin(clientId.get())}"
                const val OAUTH_CLIENT_SECRET: String = "${escapeKotlin(clientSecret.get())}"
                const val MP3_SALT: String = "${escapeKotlin(mp3Salt.get())}"
                const val SIGN_KEY: String = "${escapeKotlin(signKey.get())}"
            }
            """.trimIndent() + "\n",
        )
    }
}
kotlin.sourceSets.getByName("commonMain").kotlin.srcDir(yandexBuildConfigDir)
tasks.configureEach {
    if (name.startsWith("compile")) dependsOn(generateYandexBuildConfig)
}
