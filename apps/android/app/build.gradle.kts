import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Gloam Android shell — branded foundation for the full Chromium-based browser.
// Developed by Ayush Gupta · © 2026 Ayush Gupta
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.gloam.browser"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.gloam.browser"
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"

        // Engine integration (Chromium fork / engine adapter) lands in a later
        // milestone; abiFilters will be added with the native core (UniFFI).
        // ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signing: use a real keystore for distribution (key.properties or
            // GLOAM_KEYSTORE_* env vars). Never commit keystores.
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
}

dependencies {
    // Only official AndroidX dependency: FileProvider hands a downloaded app
    // package to the system installer via a content:// URI (file:// URIs are
    // blocked on Android 7+). Everything else is platform-only.
    implementation("androidx.core:core:1.13.1")
}
