import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Base64
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.gms.google-services")
    id("com.google.firebase.crashlytics")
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

val androidFirebaseAppId = "1:342144960790:android:39b1776b339e67ea4ce837"

// Auto-generate app/google-services.json from firebase-applet-config.json so Google Services
// and Firebase Crashlytics plugins work cleanly without hardcoding API keys in source.
run {
    val projId = fbStr("projectId")
    val apiKey = fbStr("apiKey")
    val senderId = fbStr("messagingSenderId")
    val bucket = fbStr("storageBucket")
    val webClientId = fbStr("oAuthClientId")
    if (projId.isNotEmpty() && apiKey.isNotEmpty()) {
        val gsMap = linkedMapOf(
            "project_info" to linkedMapOf(
                "project_number" to senderId.ifEmpty { "342144960790" },
                "project_id" to projId,
                "storage_bucket" to bucket,
            ),
            "client" to listOf(
                linkedMapOf(
                    "client_info" to linkedMapOf(
                        "mobilesdk_app_id" to androidFirebaseAppId,
                        "android_client_info" to linkedMapOf(
                            "package_name" to "com.watchparty.app",
                        ),
                    ),
                    "oauth_client" to if (webClientId.isNotEmpty()) {
                        listOf(
                            linkedMapOf(
                                "client_id" to webClientId,
                                "client_type" to 3,
                            ),
                        )
                    } else {
                        emptyList()
                    },
                    "api_key" to listOf(
                        linkedMapOf("current_key" to apiKey),
                    ),
                    "services" to linkedMapOf(
                        "appinvite_service" to linkedMapOf(
                            "other_platform_oauth_client" to if (webClientId.isNotEmpty()) {
                                listOf(
                                    linkedMapOf(
                                        "client_id" to webClientId,
                                        "client_type" to 3,
                                    ),
                                )
                            } else {
                                emptyList()
                            },
                        ),
                    ),
                ),
            ),
            "configuration_version" to "1",
        )
        val gsFile = file("google-services.json")
        val nextJson = JsonOutput.prettyPrint(JsonOutput.toJson(gsMap)) + "\n"
        if (!gsFile.exists() || gsFile.readText() != nextJson) {
            gsFile.writeText(nextJson)
        }
    }
}

android {
    namespace = "com.watchparty.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.watchparty.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 105
        versionName = "1.0.4"
        vectorDrawables { useSupportLibrary = true }

        resValue("string", "wp_firebase_project_id", fbStr("projectId"))
        resValue("string", "wp_firebase_app_id", androidFirebaseAppId)
        resValue("string", "wp_firebase_api_key", fbStr("apiKey"))
        resValue("string", "wp_firebase_db_id", fbStr("firestoreDatabaseId"))
        resValue("string", "wp_firebase_storage_bucket", fbStr("storageBucket"))
        resValue("string", "wp_firebase_sender_id", fbStr("messagingSenderId"))
        resValue("string", "wp_google_web_client_id", fbStr("oAuthClientId"))
        resValue("string", "wp_update_base_url", "https://ais-pre-atvpwphc26widgg4hoqxw2-699899147517.asia-southeast1.run.app")
        resValue("string", "wp_default_apk_url", "https://github.com/mrfaridop/watch-party/raw/refs/heads/main/WatchParty.apk")
        resValue("string", "wp_default_download_page_url", "https://github.com/mrfaridop/watch-party/raw/refs/heads/main/WatchParty.apk")
        resValue("string", "wp_release_notes", "Agora HD Voice Update: Ultra-low-latency APAC/India Agora Voice SDK (Game Streaming stereo mode) with automatic WebRTC M150 fallback, unified Cloudflare Worker token server, Admin Test Agora diagnostics, and Audio Mixer voice engine toggle.")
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

    buildFeatures {
        compose = true
        resValues = true
    }

    packaging {
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*",
                "/META-INF/**/LICENSE*",
                "/META-INF/**/NOTICE*",
                "/**/*.proto",
                "/DebugProbesKt.bin",
            )
        }
        jniLibs {
            useLegacyPackaging = true
            // Strip unused optional Agora dynamic extension plugins (~38 MB uncompressed)
            // while keeping core libagora-rtc-sdk, libaosl, fdkaac, ffmpeg, soundtouch intact.
            excludes += listOf(
                "**/libagora_lip_sync_extension.so",
                "**/libagora_spatial_audio_extension.so",
                "**/libagora_audio_beauty_extension.so",
                "**/libagora_ai_noise_suppression_extension.so",
                "**/libagora_ai_echo_cancellation_extension.so",
            )
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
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
    implementation("org.chromium.net:cronet-embedded:143.7445.0")
    // Jetpack DataStore (async crash-safe replacement for SharedPreferences)
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    // Jetpack Graphics Shapes (continuous G2 squircles for HyperOS-style UI)
    implementation("androidx.graphics:graphics-shapes:1.0.1")
    // Firebase Auth, Firestore, and Crashlytics
    implementation(platform("com.google.firebase:firebase-bom:33.1.2"))
    implementation("com.google.firebase:firebase-auth-ktx")
    implementation("com.google.firebase:firebase-firestore-ktx")
    implementation("com.google.firebase:firebase-crashlytics-ktx")
    implementation("androidx.credentials:credentials:1.2.2")
    implementation("androidx.credentials:credentials-play-services-auth:1.2.2")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    // WebRTC M150 peer-to-peer full-duplex voice chat with hardware/AEC3 + Cloudflare TURN support
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    // Agora Voice-Only SDK for ultra-low-latency APAC/India voice rooms (hybrid primary with WebRTC fallback)
    implementation("io.agora.rtc:voice-sdk:4.6.4")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
