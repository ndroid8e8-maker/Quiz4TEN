# MODQuest ProGuard / R8 release keep rules

# Keep Firestore and data model classes annotated with @Keep
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class com.example.firebase.** { *; }
-keepclassmembers class com.example.data.** { *; }

# Keep Kotlin Metadata for reflection/serialization compatibility
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class kotlin.Metadata { *; }

# Preserve OkHttp & Credential Manager classes used in release builds
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
