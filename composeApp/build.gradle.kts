import org.jetbrains.kotlin.gradle.dsl.JvmTarget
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
            implementation("org.jetbrains.compose.runtime:runtime:1.13.0")
            implementation("org.jetbrains.compose.foundation:foundation:1.13.0")
            implementation("org.jetbrains.compose.material:material:1.13.0")
            implementation("io.github.xephosbot:tdlib-kmp-client:1.8.71-1.0.0-alpha05")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        val desktopMain by getting { dependencies { implementation(compose.desktop.currentOs) } }
        val desktopTest by getting
        desktopTest.dependencies { implementation("org.jetbrains.compose.ui:ui-test-junit4:1.13.0") }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
    }
}
compose.desktop.application { mainClass = "com.beykus.beygram.kmp.MainKt" }
