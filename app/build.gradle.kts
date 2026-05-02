import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Reads private values (like the Gemini API key) from local.properties,
// which stays on this computer and is never uploaded
val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "com.example.companion2"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        // The app's permanent identity on Android (never change it after release: updates must match)
        applicationId = "io.github.dinosaurmike.orbit"
        minSdk = 28
        targetSdk = 37
        versionCode = 3          // raise by 1 for every release
        versionName = "0.1.2"    // what people see

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release signing: the same key every time, so each update installs over the last one (and keeps
    // Orbit's memories and settings). The key never lives in this repository: GitHub Actions puts it
    // in place from encrypted secrets (see .github/workflows/android.yml); on your own computer you
    // can point these at your copy. Without them, release builds are simply left unsigned.
    val releaseKeystore = System.getenv("ORBIT_KEYSTORE_FILE")
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("ORBIT_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ORBIT_KEY_ALIAS")
                keyPassword = System.getenv("ORBIT_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        // The app reads BuildConfig.GEMINI_API_KEY as a fallback when no key is entered in settings
        debug {
            // Test builds run from Android Studio use your own key from local.properties
            buildConfigField("String", "GEMINI_API_KEY", "\"${localProps.getProperty("GEMINI_API_KEY", "")}\"")
        }
        release {
            // Published builds never contain a key: people enter their own in settings
            buildConfigField("String", "GEMINI_API_KEY", "\"\"")
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
            // Phones only (64- and 32-bit ARM): the x86 copies of the native libraries are for PC
            // emulators and would double the download. Debug builds keep them for emulators.
            ndk {
                abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            }
            // Code shrinking is off: shrinking only part of the app (Kotlin + AndroidX) made OkHttp
            // crash at start-up (IllegalAccessError on a renamed kotlin.text class) in 0.1.0
