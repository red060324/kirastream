# Keep Kotlinx Serialization generated serializers, metadata, and domain models in :core-music
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keep class kotlin.Metadata { *; }
-dontnote kotlinx.serialization.AnnotationsKt

-keep,includedescriptorclasses class io.github.red060324.kirastream.music.**$$serializer { *; }
-keep,includedescriptorclasses class io.github.red060324.kirastream.music.provider.bilibili.** { *; }
-keep,includedescriptorclasses class io.github.red060324.kirastream.music.provider.bilibili.**$$serializer { *; }
-keep class io.github.red060324.kirastream.music.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.red060324.kirastream.music.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class io.github.red060324.kirastream.music.domain.MusicPlatform { *; }
-keep class io.github.red060324.kirastream.music.domain.AudioQuality { *; }
-keep class io.github.red060324.kirastream.music.domain.PlaylistKind { *; }
-keep class io.github.red060324.kirastream.music.domain.PlayMode { *; }
-keep class io.github.red060324.kirastream.music.domain.LxScriptImportKind { *; }
-keep class io.github.red060324.kirastream.music.domain.TrackSourceBinding { *; }
-keep class io.github.red060324.kirastream.music.domain.TrackSourceBinding$$serializer { *; }

# Keep quickjs-kt JNI entrypoints, callbacks & Kotlin types inspected across JNI
-keep class com.dokar.quickjs.** { *; }
-keep class kotlin.Unit { *; }
-keep class kotlin.UByteArray { *; }
-dontwarn com.dokar.quickjs.**
