# ---------------------------------------------------------------------------
# MathHandwrite — R8 / ProGuard rules (release builds are minified + shrunk)
#
# Goal: keep the reflective / ML-Kit / coroutine surfaces that R8 cannot see
# through, while letting everything else shrink normally.
# ---------------------------------------------------------------------------

# Keep line numbers for meaningful stack traces from release builds.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep generic signatures and annotations used by reflection / serialization.
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes *Annotation*
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations

# Keep Kotlin metadata used by kotlin / kotlinx reflection.
-keep class kotlin.Metadata { *; }
-keep class kotlin.jvm.internal.** { *; }

# ---------------------------------------------------------------------------
# ML Kit text recognition
#
# ML Kit ships optional components (extra language packs, barcode, face, …) that
# this app never loads; `-dontwarn` silences the resulting missing-class
# warnings, while the keep rule preserves the public API the SDK reflects into.
# ---------------------------------------------------------------------------
-dontwarn com.google.mlkit.**
-keep class com.google.mlkit.** { *; }

# ML Kit / Play Services transitive bits commonly referenced reflectively.
-dontwarn com.google.android.gms.**
-keep class com.google.android.gms.internal.mlkit_** { *; }

# ---------------------------------------------------------------------------
# OkHttp / Okio
#
# OkHttp references optional JDK / platform classes that do not exist on
# Android. Only the warnings need silencing; the paths used by the app
# (plain HTTPS + JSON) are not reflective.
# ---------------------------------------------------------------------------
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn java.lang.invoke.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# ---------------------------------------------------------------------------
# App model layer
#
# `MathNode` / `Models.kt` types cross the parser + renderer + Compose + test
# boundaries and drive sealed `when` branches; keeping them avoids subtle
# shrink-induced breakage at negligible size cost.
# ---------------------------------------------------------------------------
-keep class com.mathhandwrite.app.model.** { *; }

# ---------------------------------------------------------------------------
# Kotlin coroutines
#
# Coroutine internals are reached through the `Continuation` state machine and
# reflective `MainDispatcherFactory` lookups.
# ---------------------------------------------------------------------------
-dontwarn kotlinx.coroutines.**
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory { *; }
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler

# Compose / Activity plumbing that the system instantiates reflectively.
-keep class com.mathhandwrite.app.MainActivity { *; }
