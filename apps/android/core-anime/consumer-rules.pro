# Keep Kotlinx Serialization generated serializers, metadata, and DTOs in :core-anime
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keep class kotlin.Metadata { *; }
-dontnote kotlinx.serialization.AnnotationsKt

-keep,includedescriptorclasses class io.github.red060324.kirastream.data.**$$serializer { *; }
-keep class io.github.red060324.kirastream.data.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.red060324.kirastream.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class io.github.red060324.kirastream.domain.**$$serializer { *; }
-keep class io.github.red060324.kirastream.domain.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.red060324.kirastream.domain.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class io.github.red060324.kirastream.data.local.FavoriteStatus { *; }

# Ktor 3 + OkHttp + Okio + kotlinx.io + SLF4J (R8 full mode safe)
-dontwarn io.ktor.**
-dontwarn kotlinx.io.**
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-dontwarn javax.naming.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn okhttp3.**
-dontwarn okio.**

# Jsoup HTML5/XPath parser
-keeppackagenames org.jsoup.nodes
-dontwarn org.jsoup.**
