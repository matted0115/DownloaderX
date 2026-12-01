# DownloaderX ProGuard / R8 Rules
-keepattributes Signature, InnerClasses, EnclosingMethod
-keep class dev.velox.downloader.data.model.** { *; }
-keep class dev.velox.downloader.ui.navigation.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-dontwarn org.jsoup.**
-keep class com.arthenica.ffmpegkit.** { *; }
-keep class com.arthenica.smartexception.** { *; }
-dontwarn com.arthenica.ffmpegkit.**
-dontwarn com.arthenica.smartexception.**
