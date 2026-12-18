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
        val desktopMain by getting { dependencies {
            implementation(compose.desktop.currentOs)
            implementation("io.ktor:ktor-client-cio:3.3.3")
            implementation("ws.schild:jave-core:4.2.0")
            runtimeOnly("org.slf4j:slf4j-nop:2.0.18")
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
            if (audioNative != null) runtimeOnly("ws.schild:$audioNative:4.2.0")
        } }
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
