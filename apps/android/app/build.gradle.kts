import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.util.Properties

// Gloam Android shell — branded foundation for the full Chromium-based browser.
// Developed by Ayush Gupta · © 2026 Ayush Gupta
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing is read from apps/android/keystore.properties (gitignored),
// which points at the keystore kept outside the repo (%LOCALAPPDATA%\GloamSigning).
// When the file is absent (fresh clone / CI) the release build falls back to
// debug signing so it still produces an installable APK — clearly not the
// distribution key. The keystore and its password are never committed.
val keystoreProperties = Properties()
val keystorePropertiesFile = rootProject.file("keystore.properties")
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}
val hasReleaseKeystore = keystoreProperties.isNotEmpty()

android {
    namespace = "app.gloam.browser"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.gloam.browser"
        minSdk = 29
        targetSdk = 36
        versionCode = 11
        versionName = "1.5.0"

        // Engine integration (Chromium fork / engine adapter) lands in a later
        // milestone; abiFilters will be added with the native core (UniFFI).
        // ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = File(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                logger.warn("Gloam: keystore.properties not found — release will be debug-signed (not for distribution).")
                signingConfigs.getByName("debug")
            }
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
    // Official AndroidX dependencies only: core provides FileProvider (hands a
    // downloaded app package to the system installer via a content:// URI;
    // file:// URIs are blocked on Android 7+). WebKit provides document-start
    // script injection so Shield's element hiding and YouTube ad blocking run
    // before page scripts. Everything else is platform-only.
    implementation("androidx.core:core:1.13.1")
    implementation("androidx.webkit:webkit:1.17.1")
    testImplementation("junit:junit:4.13.2")
    // Real org.json for pure-JVM tests: Android's android.jar stubs throw on
    // every call, while app code uses org.json on-device.
    testImplementation("org.json:json:20240303")
}
