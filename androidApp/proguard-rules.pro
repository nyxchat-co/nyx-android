# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# Keep line numbers for debugging
-keepattributes SourceFile,LineNumberTable

# Hilt rules
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
-keep class * extends dagger.hilt.android.internal.managers.ViewComponentManager$FragmentContextWrapper { *; }

# Room database
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# Kotlin Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# Security Crypto
-keep class com.google.crypto.tink.** { *; }

# Google API Client (fix missing classes for Tink)
-dontwarn com.google.api.client.**
-keep class com.google.api.client.** { *; }
-dontwarn org.joda.time.**

# SQLCipher
-keep class net.zetetic.database.** { *; }
-keep class net.zetetic.database.sqlcipher.** { *; }
-dontwarn net.zetetic.**

# Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase
-dontwarn org.codehaus.mojo.animal_sniffer.*

# Keep exception class names (members may still be shrunk or renamed).
# Reason: failure log lines carry only the exception's type (javaClass.simpleName), never
# its message, so the type is the only signal a release log has; obfuscated it reads "a".
-keepnames class * extends java.lang.Throwable

# Strip debug/verbose/info logging from release builds.
# Reason: defence in depth behind Logger's BuildConfig.DEBUG guards — removes any
# android.util.Log.d/v/i call site that bypassed Logger, so no DID, nonce, QR payload or
# message body can reach logcat on a shipped build. Log.w/Log.e are deliberately NOT
# listed: operators need failure signal, and Logger sanitizes those messages.
# Requires the optimizing config (proguard-android-optimize.txt), which release uses.
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
    public static *** i(...);
}

# NOTE: the previous "-keep class com.nyx.kotlin.data.network.** { *; }" rule was removed.
# It matched nothing (the app package is com.nyx.nyxchat, not com.nyx.kotlin) and keeping
# the data/network layer unobfuscated would have worked against us if it ever did match.

# WebRTC (io.github.webrtc-sdk:android-prefixed, the call media engine under data/call/webrtc).
# Reason: libwebrtc's native code finds Java classes, methods and fields by name through JNI
# (FindClass/GetMethodID on the @CalledByNative methods and the configuration and stats classes),
# so R8 may neither rename nor remove any of them, and the AAR ships no consumer rules of its own.
-keep class livekit.org.webrtc.** { *; }

# WebRtcRuntime sets this field by its name, so that LiveKit does not give libwebrtc a logger.
-keep class io.livekit.android.dagger.RTCModule { private static boolean hasInitializedWebrtc; }

# Tink (Ed25519 verification for the signed organisation directory).
# Only com.google.crypto.tink.subtle.Ed25519Verify is used, so the keyset registry and its
# reflective key managers are not needed; these rules just silence the optional compile-time
# annotations Tink references but never loads at runtime.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-keep class com.google.crypto.tink.subtle.Ed25519Verify { *; }

# kotlinx.coroutines finds this handler through META-INF/services, by its name.
-keep class com.nyx.nyxchat.data.diag.QuietRefusals { <init>(); }

# The crash slot of the diagnostic log (data/diag/CrashSlot) tells our own frames by their package; classes moved
# out of it would leave a release build's crash report without one of them.
-keeppackagenames com.nyx.**
