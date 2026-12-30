# Gloam — R8/ProGuard rules for the release build.
# Developed by Ayush Gupta · © 2026 Ayush Gupta
#
# The app is platform-only (WebView, org.json, HttpURLConnection) plus the
# official androidx.core FileProvider, so the default
# proguard-android-optimize.txt rules are sufficient. These adds are defensive.

# FileProvider is referenced from the manifest and instantiated by the framework
# when a content:// URI is requested; keep it and its metadata intact.
-keep class androidx.core.content.FileProvider { *; }
-keep class android.support.v4.content.FileProvider { *; }

# JavaScript bridge methods on the local home screen must keep their names.
-keepattributes JavascriptInterface
-keepclassmembers class app.gloam.browser.MainActivity$HomeBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep line numbers / source file for readable crash logs in release builds.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
