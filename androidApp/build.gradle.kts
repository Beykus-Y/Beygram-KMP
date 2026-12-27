plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val beygramApplicationId = providers.gradleProperty("beygram.applicationId")
    .getOrElse("com.beykus.beygram.kmp.sandbox")
val releaseKeystorePath = providers.environmentVariable("ANDROID_KEYSTORE_PATH")
    .orElse(providers.environmentVariable("BEYGRAM_ANDROID_KEYSTORE_PATH"))
    .orNull
val releaseKeystorePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD")
    .orElse(providers.environmentVariable("BEYGRAM_ANDROID_KEYSTORE_PASSWORD"))
    .orNull
val releaseKeyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS")
    .orElse(providers.environmentVariable("BEYGRAM_ANDROID_KEY_ALIAS"))
    .orNull
val releaseKeyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD")
    .orElse(providers.environmentVariable("BEYGRAM_ANDROID_KEY_PASSWORD"))
    .orNull
val hasReleaseSigning = !releaseKeystorePath.isNullOrBlank() &&
    !releaseKeystorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "com.beykus.beygram.kmp.android"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = beygramApplicationId
        minSdk = 24; targetSdk = 37; versionCode = 1; versionName = "0.1.0-dev"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resValue("string", "shortcut_target_package", beygramApplicationId)
    }
    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                project(":composeApp").file("proguard-rules.pro"),
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures {
        compose = true
        resValues = true
    }
}
dependencies {
    implementation(project(":composeApp"))
    implementation(project(":design-ui"))
    implementation(project(":update-core"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.kotlinx.coroutines.core)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    // Instrumented settings tests exercise the real Ghost controller exposed by Telegram.
    androidTestImplementation(project(":ghost-core"))
    // Synthetic native account protocol fixture, not a production API dependency.
    androidTestImplementation(libs.tdlib.kmp.client)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
