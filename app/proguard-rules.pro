# DownloaderX ProGuard / R8 Rules
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, JavascriptInterface

# Preserve WebView JavaScript capture bridge methods & annotations
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class dev.velox.downloader.ui.screens.** {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class dev.velox.downloader.ui.screens.** {
    @android.webkit.JavascriptInterface <methods>;
}

# Preserve Room entities, DAOs, models, and type-safe Navigation routes
-keep class dev.velox.downloader.data.model.** { *; }
-keep class dev.velox.downloader.data.db.** { *; }
-keep class dev.velox.downloader.ui.navigation.** { *; }

# Preserve FFmpegKit & FFprobeKit JNI bindings
-keep class com.arthenica.ffmpegkit.** { *; }
-keep class com.arthenica.smartexception.** { *; }
-dontwarn com.arthenica.ffmpegkit.**
-dontwarn com.arthenica.smartexception.**

# Jsoup & OkHttp optional platform hooks
-dontwarn org.jsoup.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
