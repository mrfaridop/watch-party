import groovy.json.JsonSlurper
import java.util.Base64
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

val firebaseConfig: Map<String, Any?> = run {
    val f = rootProject.file("firebase-applet-config.json")
    if (f.exists()) {
        @Suppress("UNCHECKED_CAST")
        (JsonSlurper().parse(f) as? Map<String, Any?>) ?: emptyMap()
    } else {
        emptyMap()
    }
}

fun fbStr(key: String): String = (firebaseConfig[key] as? String)?.trim().orEmpty()

android {
    namespace = "com.watchparty.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.watchparty.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 84
        versionName = "0.3.70"
        vectorDrawables { useSupportLibrary = true }
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

        resValue("string", "wp_firebase_project_id", fbStr("projectId"))
        resValue("string", "wp_firebase_app_id", "1:342144960790:android:39b1776b339e67ea4ce837")
        resValue("string", "wp_firebase_api_key", fbStr("apiKey"))
        resValue("string", "wp_firebase_db_id", fbStr("firestoreDatabaseId"))
        resValue("string", "wp_firebase_storage_bucket", fbStr("storageBucket"))
        resValue("string", "wp_firebase_sender_id", fbStr("messagingSenderId"))
        resValue("string", "wp_google_web_client_id", fbStr("oAuthClientId"))
        resValue("string", "wp_update_base_url", "https://ais-pre-atvpwphc26widgg4hoqxw2-699899147517.asia-southeast1.run.app")
        resValue("string", "wp_default_apk_url", "https://github.com/mrfaridop/watch-party/raw/refs/heads/main/WatchParty.apk")
        resValue("string", "wp_default_download_page_url", "https://github.com/mrfaridop/watch-party/raw/refs/heads/main/WatchParty.apk")
        resValue("string", "wp_release_notes", "Switched direct APK update link to GitHub raw release hosting plus all Jetpack Compose motion upgrades: sliding tab capsules, live equalizer bars, Play/Pause morph, double-tap seek ripples, swipe-left queue remove, search shimmers, and sonar voice mic rings.")
    }

    val debugKs = rootProject.file("debug.keystore")
    val debugKsB64 = rootProject.file("debug.keystore.base64")
    if ((!debugKs.exists() || debugKs.length() == 0L) && debugKsB64.exists()) {
        debugKs.writeBytes(Base64.getMimeDecoder().decode(debugKsB64.readText()))
    }
    signingConfigs {
        if (debugKs.exists()) {
            create("debugConfig") {
                storeFile = debugKs
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        create("release") {
            if (keystoreProps.isNotEmpty()) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            if (debugKs.exists()) {
                signingConfig = signingConfigs.getByName("debugConfig")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = when {
                keystoreProps.isNotEmpty() -> signingConfigs.getByName("release")
                debugKs.exists() -> signingConfigs.getByName("debugConfig")
                else -> signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        jniLibs { useLegacyPackaging = true }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
    // Media3 ExoPlayer — native YouTube playback for the Party tab (Option B).
    val media3Version = "1.3.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-exoplayer-dash:$media3Version")
    implementation("androidx.media3:media3-datasource:$media3Version")
    implementation("androidx.media3:media3-datasource-cronet:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")
    // Chromium Cronet native HTTP/3 (QUIC) + Brotli engine for faster YouTube streaming
    implementation("org.chromium.net:cronet-embedded:119.6045.31")
    // Jetpack DataStore (async crash-safe replacement for SharedPreferences)
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    // Jetpack Graphics Shapes (continuous G2 squircles for HyperOS-style UI)
    implementation("androidx.graphics:graphics-shapes:1.0.1")
    // Optional Google Sign-In + Firestore saved friend sync
    implementation(platform("com.google.firebase:firebase-bom:33.1.2"))
    implementation("com.google.firebase:firebase-auth-ktx")
    implementation("com.google.firebase:firebase-firestore-ktx")
    implementation("androidx.credentials:credentials:1.2.2")
    implementation("androidx.credentials:credentials-play-services-auth:1.2.2")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    // WebRTC peer-to-peer full-duplex voice chat with hardware AEC/NS
    implementation("io.getstream:stream-webrtc-android:1.3.10")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
