# Keep Kotlinx Serialization generated serializers, metadata, and domain value objects/enums in :core-common
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keep class kotlin.Metadata { *; }
-dontnote kotlinx.serialization.AnnotationsKt

-keep,includedescriptorclasses class io.github.red060324.kirastream.core.**$$serializer { *; }
-keep class io.github.red060324.kirastream.core.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.red060324.kirastream.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class io.github.red060324.kirastream.core.domain.model.DomainId { *; }
-keep class io.github.red060324.kirastream.core.domain.model.StorageTier { *; }
-keep class io.github.red060324.kirastream.core.domain.model.DownloadState { *; }
-keep class io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem { *; }

# Ktor 3 + OkHttp + Okio + kotlinx.io + SLF4J (R8 full mode safe)
-dontwarn io.ktor.**
-dontwarn kotlinx.io.**
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-dontwarn javax.naming.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn okhttp3.**
-dontwarn okio.**
