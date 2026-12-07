# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.kts.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Keep line numbers for meaningful stack traces.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep generic signatures and annotations used by reflection / serialization.
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes *Annotation*

# Keep Kotlin metadata used by kotlinx.serialization / reflection.
-keep class kotlin.Metadata { *; }

# ML Kit text recognition.
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

# OkHttp / Okio.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**

# Keep the app's AST / model types reachable (used across Compose + OCR layers).
-keep class com.mathhandwrite.app.model.** { *; }
