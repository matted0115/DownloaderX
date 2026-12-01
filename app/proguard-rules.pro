# DownloaderX ProGuard / R8 Rules
-keepattributes Signature, InnerClasses, EnclosingMethod
-keep class dev.velox.downloader.data.model.** { *; }
-keep class dev.velox.downloader.ui.navigation.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-dontwarn org.jsoup.**
