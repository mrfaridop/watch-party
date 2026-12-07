# Keep Google Credential Manager / Identity / Firebase Auth & Firestore reflection targets
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

-keep class com.watchparty.app.** { *; }

# AndroidX Credentials & Google ID
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-dontwarn androidx.credentials.**
-dontwarn com.google.android.libraries.identity.googleid.**

# Media3 / ExoPlayer HLS & Progressive extractors
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Firebase SDK safety keeps
-keepclassmembers class * {
    @com.google.firebase.firestore.PropertyName <fields>;
    @com.google.firebase.firestore.PropertyName <methods>;
}
-dontwarn com.google.firebase.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# WebRTC P2P Voice Chat
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# Keep Compose 1.6 LocalLifecycleOwner reflection bridge for lifecycle-runtime-compose 2.8
-keep class androidx.compose.ui.platform.AndroidCompositionLocals_androidKt { *; }
