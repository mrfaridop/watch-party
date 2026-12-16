# Keep stack trace & reflection metadata for Firebase Crashlytics / Coroutines / Compose
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

# AndroidX Credentials & Google ID (consumer rules already cover playservices provider)
-keep class com.google.android.libraries.identity.googleid.GoogleIdTokenCredential { *; }
-keep class com.google.android.libraries.identity.googleid.GetGoogleIdOption { *; }
-dontwarn androidx.credentials.**
-dontwarn com.google.android.libraries.identity.googleid.**

# Media3 / ExoPlayer ships official consumer proguard.txt; suppress optional extractor warnings only
-dontwarn androidx.media3.**

# Firebase SDK & Crashlytics safety keeps
-keepclassmembers class * {
    @com.google.firebase.firestore.PropertyName <fields>;
    @com.google.firebase.firestore.PropertyName <methods>;
}
-keep class com.google.firebase.crashlytics.** { *; }
-dontwarn com.google.firebase.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# WebRTC P2P Audio-Only Voice Chat: keep JNI bridge & core audio/peer classes without forcing unused Camera/GL/Video UI classes
-keep class org.webrtc.audio.** { *; }
-keep class org.webrtc.NetworkMonitor** { *; }
-keep class org.webrtc.NetworkChangeDetector** { *; }
-keep class org.webrtc.PeerConnection** { *; }
-keep class org.webrtc.PeerConnectionFactory** { *; }
-keep class org.webrtc.ContextUtils { *; }
-keep class org.webrtc.NativeLibrary** { *; }
-keep class org.webrtc.JniCommon { *; }
-keep class org.webrtc.JniHelper { *; }
-keep class org.webrtc.Logging** { *; }
-keep class org.webrtc.WebRtcClassLoader { *; }
-keep class org.webrtc.CalledByNative** { *; }
-keepclasseswithmembers class org.webrtc.** {
    @org.webrtc.CalledByNative <methods>;
}
-keepclasseswithmembers class org.webrtc.** {
    @org.webrtc.CalledByNativeUnchecked <methods>;
}
-keepclasseswithmembers class org.webrtc.** {
    native <methods>;
}
-dontwarn org.webrtc.**

# Keep Compose LocalLifecycleOwner reflection bridge
-keep class androidx.compose.ui.platform.AndroidCompositionLocals_androidKt { *; }

# Chromium Cronet ships official consumer proguard.txt; keep embedded provider entry point explicitly
-keep class org.chromium.net.impl.NativeCronetProvider { *; }
-dontwarn org.chromium.net.**
-dontwarn org.chromium.base.**
-dontwarn org.chromium.build.**

# Jetpack DataStore ships official consumer proguard.txt
-dontwarn androidx.datastore.**

# Agora Voice-Only SDK: keep native JNI callbacks and RTC engine classes
-keep class io.agora.** { *; }
-dontwarn io.agora.**


