# Keep Kotlinx Serialization generated serializers and annotated DTOs
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, RuntimeVisibleAnnotations
-dontnote kotlinx.serialization.AnnotationsKt

-keep,includedescriptorclasses class io.github.red060324.kirastream.data.remote.**$$serializer { *; }
-keepclassmembers class io.github.red060324.kirastream.data.remote.** {
    *** Companion;
}
-keep,includedescriptorclasses class io.github.red060324.kirastream.data.rule.**$$serializer { *; }
-keepclassmembers class io.github.red060324.kirastream.data.rule.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.red060324.kirastream.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep WebView @JavascriptInterface callbacks (critical for WebViewStreamSniffer in Release builds)
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Retrofit & OkHttp
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn javax.annotation.**
-dontwarn kotlin.Unit
-dontwarn retrofit2.KotlinExtensions
-dontwarn retrofit2.KotlinExtensions$*
-dontwarn okhttp3.**
-dontwarn okio.**

# Media3 ExoPlayer & Jsoup HTML5/XPath parser
-dontwarn androidx.media3.**
-keeppackagenames org.jsoup.nodes
-dontwarn org.jsoup.**
