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

# Apache PDFBox-Android (PDF assembly, inspection & text extraction)
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class com.tom_roush.harmony.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn com.tom_roush.fontbox.**
-dontwarn org.bouncycastle.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**

# Coil image loading & Kotlin Serialization
-keep class coil.** { *; }
-dontwarn coil.**
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class dev.velox.downloader.**$$serializer { *; }
-keepclassmembers class dev.velox.downloader.** { *** Companion; }
-keepclasseswithmembers class dev.velox.downloader.** { kotlinx.serialization.KSerializer serializer(...); }
