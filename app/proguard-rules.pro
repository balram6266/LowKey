# Keep NewPipeExtractor & Rhino / Mozilla JS classes
-keep class org.schabi.newpipe.** { *; }
-dontwarn org.schabi.newpipe.**
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.lowkey.music.**$$serializer { *; }
-keepclassmembers class com.lowkey.music.** {
    *** Companion;
}
-keepclasseswithmembers class com.lowkey.music.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Media3
-keep class androidx.media3.** { *; }

# Retrofit & LrcLibApi
-keep interface com.lowkey.music.data.remote.lyrics.LrcLibApi { *; }
-keepclassmembers interface com.lowkey.music.data.remote.lyrics.LrcLibApi { *; }
-keepattributes Signature, Exceptions, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations

# Keep Serializable models
-keep @kotlinx.serialization.Serializable class com.lowkey.music.** { *; }

# Keep WorkManager update worker & Hilt entry point
-keep class com.lowkey.music.data.remote.update.UpdateCheckWorker* { *; }
