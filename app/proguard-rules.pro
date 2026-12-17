# Keep stack trace & reflection metadata for Firebase Crashlytics / Coroutines / Compose
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

# AndroidX Credentials & Google ID (keep GetSignInWithGoogleOption, GetGoogleIdOption, GoogleIdTokenCredential)
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keep class androidx.credentials.playservices.** { *; }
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

# Room / WorkManager (R8 full mode strips <init>() from RoomDatabase_Impl because room-runtime-2.6.1 only keeps the class name)
-keep class * extends androidx.room.RoomDatabase {
    public <init>();
}
-keep class androidx.work.impl.WorkDatabase_Impl {
    public <init>();
}
-keep class com.watchparty.app.core.sync.OutboxSyncWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.watchparty.app.core.sync.DeviceHeartbeatWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep-Alive 4-layer components (DuoCall-style survival architecture)
-keep class com.watchparty.app.core.keepalive.PresenceService {
    public <init>();
}
-keep class com.watchparty.app.core.keepalive.KeepAliveJobService {
    public <init>();
}
-keep class com.watchparty.app.core.keepalive.KeepAliveAlarmReceiver {
    public <init>();
}

# Firebase ComponentRegistrars (keep no-arg constructors for reflective discovery under R8 full mode)
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
}


