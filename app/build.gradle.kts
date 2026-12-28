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
        versionCode = 9
        versionName = "2.2.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    // One fixed signing key for every build, so a new APK can be installed over the old one
    // (GitHub makes a new random debug key on each run, which causes "App not installed").
    // This is a personal debug key, not for the Play Store.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // use the NDK that the build machine already has (avoids a download that can fail)
    System.getenv("ANDROID_NDK_LATEST_HOME")?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { ndkVersion = it }
    buildFeatures { compose = true }
    testOptions { unitTests { isReturnDefaultValues = true } }
}

// Install test variant: store native libraries compressed (older style). Build with -PlegacyNative=true
if (project.hasProperty("legacyNative")) {
    android { packaging { jniLibs { useLegacyPackaging = true } } }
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
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.zxing:core:3.5.3")
}
