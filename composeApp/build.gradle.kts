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
    iosArm64(); iosSimulatorArm64()
    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime); implementation(compose.foundation); implementation(compose.material)
            implementation("io.github.xephosbot:tdlib-kmp-client:1.8.71-1.0.0-alpha05")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        val desktopMain by getting { dependencies { implementation(compose.desktop.currentOs) } }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
compose.desktop.application { mainClass = "com.beykus.beygram.kmp.MainKt" }
