package com.watchparty.app

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.watchparty.app.core.push.WatchPartyFirebase

/**
 * Application entry point that initializes Firebase Crashlytics early in the process
 * so startup, Compose, ExoPlayer, and WebRTC crashes are all captured automatically.
 */
class WatchPartyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppSettingsStore.init(this)
        DeviceInstallTracker.registerBluetoothBatteryReceiver(this)
        DeviceInstallTracker.registerCameraStatusMonitor(this)
        DeviceInstallTracker.registerCallStatusMonitor(this)
        DeviceInstallTracker.registerNetworkStatusMonitor(this)
        CrashReporter.init(this)
        com.watchparty.app.core.sync.OutboxSyncWorker.enqueue(this)
        com.watchparty.app.core.sync.DeviceHeartbeatWorker.schedulePeriodic(this)
        com.watchparty.app.core.sync.DeviceHeartbeatWorker.runExpeditedNow(this)
        com.watchparty.app.core.push.FcmTokenManager.refreshAndSync(this)
        com.watchparty.app.core.keepalive.KeepAliveJobService.schedule(this)
        com.watchparty.app.core.keepalive.KeepAliveAlarm.schedule(this)
        com.watchparty.app.core.keepalive.PresenceService.start(this)
    }
}

/**
 * Safe wrapper around Firebase Crashlytics for custom keys, breadcrumbs, user binding,
 * non-fatal exception reporting, and Admin test crash verification.
 */
object CrashReporter {
    private const val TAG = "CrashReporter"

    @Volatile
    private var ready: Boolean = false

    @Volatile
    private var appVersionLabel: String = "unknown"

    fun init(app: Application) {
        try {
            WatchPartyFirebase.app(app)
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.setCrashlyticsCollectionEnabled(true)

            val pkgInfo = try {
                app.packageManager.getPackageInfo(app.packageName, 0)
            } catch (_: Throwable) {
                null
            }
            val verName = pkgInfo?.versionName?.takeIf { it.isNotBlank() } ?: "unknown"
            val verCode = pkgInfo?.let { PackageInfoCompat.getLongVersionCode(it).toInt() } ?: 0
            val isDebuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            appVersionLabel = "v$verName (Build $verCode)"

            crashlytics.setCustomKey("app_version_name", verName)
            crashlytics.setCustomKey("app_version_code", verCode)
            crashlytics.setCustomKey("build_type", if (isDebuggable) "debug" else "release")
            crashlytics.log("WatchPartyApp started: $appVersionLabel [${if (isDebuggable) "debug" else "release"}]")
            ready = true
        } catch (t: Throwable) {
            Log.w(TAG, "Crashlytics init skipped: ${t.message}")
        }
    }

    fun isReady(): Boolean = ready

    fun setUser(uid: String?, signedIn: Boolean) {
        if (!ready) return
        try {
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.setUserId(uid?.trim().orEmpty())
            crashlytics.setCustomKey("signed_in", signedIn)
        } catch (_: Throwable) {
        }
    }

    fun setRoomContext(roomCode: String?, videoId: String? = null, source: String? = null) {
        if (!ready) return
        try {
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.setCustomKey("in_room", !roomCode.isNullOrBlank())
            if (videoId != null) {
                crashlytics.setCustomKey("current_video_id", videoId.take(24))
            }
            if (source != null) {
                crashlytics.setCustomKey("media_source", source.take(24))
            }
        } catch (_: Throwable) {
        }
    }

    fun log(message: String) {
        if (!ready || message.isBlank()) return
        try {
            FirebaseCrashlytics.getInstance().log(message.take(240))
        } catch (_: Throwable) {
        }
    }

    fun recordNonFatal(tag: String, throwable: Throwable, contextMsg: String? = null) {
        if (!ready) return
        try {
            val crashlytics = FirebaseCrashlytics.getInstance()
            if (!contextMsg.isNullOrBlank()) {
                crashlytics.log("[$tag] ${contextMsg.take(200)}")
            }
            crashlytics.recordException(throwable)
        } catch (_: Throwable) {
        }
    }

    fun sendTestNonFatal(): Boolean {
        if (!ready) return false
        return try {
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.log("Admin triggered non-fatal Crashlytics test ($appVersionLabel)")
            crashlytics.recordException(
                IllegalStateException("Watch Party Crashlytics Non-Fatal Verification ($appVersionLabel)"),
            )
            crashlytics.sendUnsentReports()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun triggerTestCrash(): Nothing {
        log("Admin triggered intentional fatal Crashlytics test ($appVersionLabel)")
        throw RuntimeException("Watch Party Crashlytics Test Crash ($appVersionLabel)")
    }
}
