# Keep Kotlinx Serialization generated serializers, metadata, and annotated DTOs
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keep class kotlin.Metadata { *; }
-dontnote kotlinx.serialization.AnnotationsKt

-keep,includedescriptorclasses class io.github.red060324.kirastream.data.**$$serializer { *; }
-keep class io.github.red060324.kirastream.data.** {
    *** Companion;
}
-keep class io.github.red060324.kirastream.data.local.FavoriteStatus { *; }
-keepclasseswithmembers class io.github.red060324.kirastream.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep WebView @JavascriptInterface callbacks (critical for WebViewStreamSniffer in Release builds)
-keep public class io.github.red060324.kirastream.data.rule.KiraSniffJsBridge {
    public *;
}
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Ktor 3, OkHttp, Okio, kotlinx.io & SLF4J (R8 full mode safe)
-keepattributes Signature, InnerClasses, EnclosingMethod
-dontwarn io.ktor.**
-dontwarn kotlinx.io.**
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-dontwarn javax.naming.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn javax.annotation.**
-dontwarn kotlin.Unit
-dontwarn okhttp3.**
-dontwarn okio.**

# Media3 ExoPlayer & Jsoup HTML5/XPath parser
-dontwarn androidx.media3.**
-keeppackagenames org.jsoup.nodes
-dontwarn org.jsoup.**
