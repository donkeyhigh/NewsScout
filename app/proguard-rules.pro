# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.scout.notifier.**$$serializer { *; }
-keepclassmembers class com.scout.notifier.** {
    *** Companion;
}
-keepclasseswithmembers class com.scout.notifier.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp & Jsoup
-dontwarn okhttp3.**
-dontwarn okio.**
-keeppackagenames org.jsoup.nodes

# Room
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *

# Tink / Security Crypto compile-time annotations
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
