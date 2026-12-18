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
            implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.7.1")
        }
        androidMain.dependencies { implementation("androidx.activity:activity-compose:1.12.4"); implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0"); implementation("io.ktor:ktor-client-cio:3.3.3") }
        val desktopMain by getting { dependencies { implementation(compose.desktop.currentOs); implementation("io.ktor:ktor-client-cio:3.3.3"); implementation("net.java.dev.jna:jna:5.17.0") } }
        desktopMain.dependencies { implementation("io.github.jaredmdobson:concentus:1.0.2") }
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
