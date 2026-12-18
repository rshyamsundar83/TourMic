plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.tripmic.app"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.tripmic.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "2.0.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

// AI noise remover (RNNoise, C). Build without it by adding -PnoNative=true; the app then uses the built-in noise remover.
if (!project.hasProperty("noNative")) {
    android {
        externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("com.google.mlkit:translate:17.0.3")
}
