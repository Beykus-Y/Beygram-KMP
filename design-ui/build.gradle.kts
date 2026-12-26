plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    android {
        namespace = "com.beykus.beygram.kmp.ui"
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 24
    }
    jvm("desktop")
    iosArm64()
    iosSimulatorArm64()
    jvmToolchain(21)
    applyDefaultHierarchyTemplate()

    sourceSets {
        val skiaMain by creating {
            dependsOn(commonMain.get())
            dependencies { implementation("org.jetbrains.compose.ui:ui-skiko:1.13.0") }
        }
        val desktopMain by getting {
            dependsOn(skiaMain)
            dependencies {
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
                // Reuse the exact JAVE version already bundled by composeApp for desktop audio.
                implementation(libs.jave.core)
                runtimeOnly(libs.slf4j.nop)
                val videoOs = System.getProperty("os.name").lowercase()
                val videoArch = System.getProperty("os.arch").lowercase()
                val videoNative = when {
                    videoOs.contains("windows") && videoArch in setOf("amd64", "x86_64") -> "jave-nativebin-win64"
                    videoOs.contains("windows") && videoArch == "aarch64" -> "jave-nativebin-win-arm64"
                    videoOs.contains("linux") && videoArch in setOf("amd64", "x86_64") -> "jave-nativebin-linux64"
                    videoOs.contains("linux") && videoArch == "aarch64" -> "jave-nativebin-linux-arm64"
                    videoOs.contains("mac") && videoArch in setOf("amd64", "x86_64") -> "jave-nativebin-osx64"
                    videoOs.contains("mac") && videoArch == "aarch64" -> "jave-nativebin-osxm1"
                    else -> null
                }
                if (videoNative != null) runtimeOnly("ws.schild:$videoNative:${libs.versions.jave.get()}")
            }
        }
        val iosMain by getting { dependsOn(skiaMain) }
        commonMain.dependencies {
            api("org.jetbrains.compose.runtime:runtime:1.13.0")
            api("org.jetbrains.compose.ui:ui:1.13.0")
            implementation("org.jetbrains.compose.foundation:foundation:1.13.0")
            implementation("org.jetbrains.compose.material3:material3:1.13.0")
        }
        val desktopTest by getting
        desktopTest.dependencies {
            implementation(compose.desktop.currentOs)
            implementation("org.jetbrains.compose.ui:ui-test-junit4:1.13.0")
        }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
