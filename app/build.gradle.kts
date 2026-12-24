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
        val gs = file("google-services.json")
        if (gs.exists()) {
            @Suppress("UNCHECKED_CAST")
            val parsed = (JsonSlurper().parse(gs) as? Map<String, Any?>) ?: emptyMap()
            @Suppress("UNCHECKED_CAST")
            val projInfo = (parsed["project_info"] as? Map<String, Any?>) ?: emptyMap()
            @Suppress("UNCHECKED_CAST")
            val clients = (parsed["client"] as? List<Map<String, Any?>>) ?: emptyList()
            val firstClient = clients.firstOrNull() ?: emptyMap()
            @Suppress("UNCHECKED_CAST")
            val apiKeys = (firstClient["api_key"] as? List<Map<String, Any?>>) ?: emptyList()
            @Suppress("UNCHECKED_CAST")
            val oauthClients = (firstClient["oauth_client"] as? List<Map<String, Any?>>) ?: emptyList()
            val webClient = oauthClients.firstOrNull { (it["client_type"] as? Number)?.toInt() == 3 }
                ?: oauthClients.firstOrNull()
            mapOf(
                "projectId" to (projInfo["project_id"] as? String).orEmpty(),
                "storageBucket" to (projInfo["storage_bucket"] as? String).orEmpty(),
                "messagingSenderId" to (projInfo["project_number"] as? String).orEmpty(),
                "apiKey" to (apiKeys.firstOrNull()?.get("current_key") as? String).orEmpty(),
                "oAuthClientId" to (webClient?.get("client_id") as? String).orEmpty(),
                "firestoreDatabaseId" to "ai-studio-watchparty-722e2b2b-ae77-4686-af69-d4ad5a57caeb",
            )
        } else {
            emptyMap()
        }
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
        versionCode = 132
        versionName = "1.1.16"
        vectorDrawables { useSupportLibrary = true }
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

        resValue("string", "wp_firebase_project_id", fbStr("projectId"))
        resValue("string", "wp_firebase_app_id", androidFirebaseAppId)
        resValue("string", "wp_firebase_api_key", fbStr("apiKey"))
        resValue("string", "wp_firebase_db_id", fbStr("firestoreDatabaseId"))
        resValue("string", "wp_firebase_storage_bucket", fbStr("storageBucket"))
        resValue("string", "wp_firebase_sender_id", fbStr("messagingSenderId"))
        resValue("string", "wp_google_web_client_id", fbStr("oAuthClientId"))
        resValue("string", "wp_update_base_url", "")
        resValue("string", "wp_default_apk_url", "https://github.com/mrfaridop/watch-party/releases/latest/download/WatchParty.apk")
        resValue("string", "wp_default_download_page_url", "https://github.com/mrfaridop/watch-party/releases/latest/download/WatchParty.apk")
        resValue("string", "wp_release_notes", "Watch Party v1.1.16 (Build 132): Comprehensive stability, sync, audio, voice, security & UI bugfix release (68 verified fixes) — fixes background PresenceService/DeviceHeartbeatWorker self-cancellation loop, serverClockOffsetMs drift poisoning, reaction ON/OFF snapshot replay flips, Manual Mix Deck/crossfade races & Echo-Cut slow-mo lock, standby STATE_ENDED, fallback 403 audioOptions, chat midnight duplicate-key crash & swipe-to-reply stale data, non-finite seek Slider, Android 14+ incoming invite CallStyle drop, POST_NOTIFICATIONS gating, FCM dedup/collision IDs, AdminLiveTalk active-call teardown & mic sync, VoiceNoteEngine/CloudSync leaks, OutboxSyncWorker voice-note data loss, App Lock ERROR_HW_UNAVAILABLE fail-open bypass, single-member bricked rooms, WatchPartyDb stale room_meta, Google Drive OAuth scope cleanup, and all Home v1.1.15 polish items (live sorting, Search Back/IME FAB/gap/reset, Mini-Player timer/unread, Light contrast & Hindi labels).")
    }

    val unifiedKeystoreB64 = (
        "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"
    )
    val debugKs = rootProject.file("debug.keystore")
    val debugKsB64 = rootProject.file("debug.keystore.base64")
    if (!debugKs.exists() || debugKs.length() == 0L) {
        val rawB64 = if (debugKsB64.exists() && debugKsB64.readText().isNotBlank()) {
            debugKsB64.readText()
        } else {
            unifiedKeystoreB64
        }
        debugKs.writeBytes(Base64.getMimeDecoder().decode(rawB64))
    }
    signingConfigs {
        create("unified") {
            storeFile = debugKs
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            if (keystoreProps.isNotEmpty()) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            } else {
                storeFile = debugKs
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("unified")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (keystoreProps.isNotEmpty()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("unified")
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

    androidResources {
        localeFilters += listOf("en", "hi")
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
    implementation("androidx.fragment:fragment-ktx:1.8.9")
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
    // Google Play Services Cronet HTTP/3 (QUIC) + Brotli engine (shared, saves ~5.4 MB APK size)
    implementation("com.google.android.gms:play-services-cronet:18.1.1")
    // Pin transitive Cronet API/shared to 143.7445.0 so AGP 9 manifest merger sees unique namespaces
    // (141.7340.3 collides on package="org.chromium.net").
    implementation("org.chromium.net:cronet-api:143.7445.0")
    implementation("org.chromium.net:cronet-shared:143.7445.0")
    // Jetpack DataStore (async crash-safe replacement for SharedPreferences)
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    // Jetpack Graphics Shapes (continuous G2 squircles for HyperOS-style UI)
    implementation("androidx.graphics:graphics-shapes:1.0.1")
    // Biometric / device-credential App Lock
    implementation("androidx.biometric:biometric:1.1.0")
    // WorkManager for reliable offline chat & voice-note retry queue
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    // Firebase Auth, Firestore, Crashlytics, Cloud Messaging (FCM), and Storage (voice notes)
    implementation(platform("com.google.firebase:firebase-bom:33.1.2"))
    implementation("com.google.firebase:firebase-auth-ktx")
    implementation("com.google.firebase:firebase-firestore-ktx")
    implementation("com.google.firebase:firebase-crashlytics-ktx")
    implementation("com.google.firebase:firebase-messaging-ktx")
    implementation("com.google.firebase:firebase-storage-ktx")
    implementation("androidx.credentials:credentials:1.2.2")
    implementation("androidx.credentials:credentials-play-services-auth:1.2.2")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    // Agora Voice SDK for ultra-low-latency APAC/India live voice calls
    implementation("io.agora.rtc:voice-sdk:4.6.4")
}
