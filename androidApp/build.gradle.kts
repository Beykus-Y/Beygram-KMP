plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.beykus.beygram.kmp.android"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.beykus.beygram.kmp.sandbox"
        minSdk = 24; targetSdk = 37; versionCode = 1; versionName = "0.1.0-dev"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures { compose = true }
}
dependencies {
    implementation(project(":composeApp"))
    implementation(project(":design-ui"))
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.13.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.13.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}

dependencies { implementation(project(":update-core")); implementation("androidx.core:core:1.16.0") }
