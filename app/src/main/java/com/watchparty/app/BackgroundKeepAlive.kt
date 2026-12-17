package com.watchparty.app

import android.Manifest
import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

data class KeepAliveStatus(
    val batteryUnrestricted: Boolean,
    val notificationsGranted: Boolean,
    val hasOemAutostartScreen: Boolean,
    val oemLabel: String,
    val exactAlarmsAllowed: Boolean = true,
    val isXiaomiHyperOs: Boolean = false,
    val hasOemBatteryScreen: Boolean = false,
)

/**
 * Android & HyperOS/MIUI background survival helper:
 * - Checks and requests Battery Optimization exemption ("Unrestricted / No restrictions").
 * - Opens Xiaomi/HyperOS PowerKeeper per-app battery screen (`No restrictions`) and OEM Autostart settings.
 * - Handles boot & app-update broadcasts so channels, expedited recovery, and listeners restart immediately.
 */
object BackgroundKeepAlive {

    private val oemAutostartIntents: List<Pair<String, String>> = listOf(
        // Xiaomi / Redmi / POCO (MIUI & HyperOS)
        "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
        // OnePlus / OxygenOS / ColorOS / Realme / Oppo
        "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
        "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
        "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
        "com.oplus.battery" to "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity",
        "com.oneplus.security" to "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
        // Vivo / iQOO
        "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
        "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
        // Huawei / Honor
        "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity",
        // Asus / Samsung fallback
        "com.asus.mobilemanager" to "com.asus.mobilemanager.powersaver.PowerSaverSettings",
    )

    private val oemBatteryIntents: List<Pair<String, String>> = listOf(
        "com.miui.powerkeeper" to "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
        "com.miui.powerkeeper" to "com.miui.powerkeeper.ui.HiddenAppsContainerManagementActivity",
        "com.oplus.battery" to "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity",
    )

    fun isXiaomiFamily(): Boolean {
        val m = Build.MANUFACTURER.orEmpty().trim()
        return m.equals("xiaomi", true) || m.equals("redmi", true) || m.equals("poco", true)
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        return try {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        } catch (_: Throwable) {
            false
        }
    }

    fun isNotificationPermissionGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun canResolveIntent(context: Context, intent: Intent): Boolean {
        val pm = context.packageManager
        val resolved = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        } catch (_: Throwable) {
            null
        }
        return resolved != null
    }

    fun resolveOemAutostartIntent(context: Context): Intent? {
        for ((pkg, cls) in oemAutostartIntents) {
            val intent = Intent().apply {
                component = ComponentName(pkg, cls)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (canResolveIntent(context, intent)) return intent
        }
        return null
    }

    fun resolveOemBatteryIntent(context: Context): Intent? {
        for ((pkg, cls) in oemBatteryIntents) {
            val intent = Intent().apply {
                component = ComponentName(pkg, cls)
                if (pkg == "com.miui.powerkeeper" && cls.endsWith("HiddenAppsConfigActivity")) {
                    putExtra("package_name", context.packageName)
                    putExtra("package_label", "Watch Party")
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (canResolveIntent(context, intent)) return intent
        }
        return null
    }

    fun detectOemLabel(): String {
        val m = Build.MANUFACTURER.orEmpty().trim()
        return when {
            m.equals("xiaomi", true) || m.equals("redmi", true) || m.equals("poco", true) -> "HyperOS / MIUI"
            m.equals("oneplus", true) -> "OxygenOS"
            m.equals("realme", true) || m.equals("oppo", true) -> "ColorOS / Realme"
            m.equals("vivo", true) || m.equals("iqoo", true) -> "Funtouch / OriginOS"
            m.equals("samsung", true) -> "One UI"
            m.isNotBlank() -> m.replaceFirstChar { it.uppercase() }
            else -> "Android"
        }
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return try {
            val am = context.applicationContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            am?.canScheduleExactAlarms() == true
        } catch (_: Throwable) {
            false
        }
    }

    fun readStatus(context: Context): KeepAliveStatus {
        return KeepAliveStatus(
            batteryUnrestricted = isBatteryOptimizationIgnored(context),
            notificationsGranted = isNotificationPermissionGranted(context),
            hasOemAutostartScreen = resolveOemAutostartIntent(context) != null,
            oemLabel = detectOemLabel(),
            exactAlarmsAllowed = canScheduleExactAlarms(context),
            isXiaomiHyperOs = isXiaomiFamily(),
            hasOemBatteryScreen = resolveOemBatteryIntent(context) != null,
        )
    }

    /** Opens Android 12+ Alarms & reminders screen so KeepAliveAlarm can fire on time in Doze. */
    fun openExactAlarmSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val intent = Intent(
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:${context.packageName}"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return true
            } catch (_: Throwable) {
            }
        }
        return openAppDetailsSettings(context)
    }

    /** Opens the direct Android system dialog to allow Watch Party unrestricted background battery. */
    fun requestIgnoreBatteryOptimizations(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(directIntent)
            return true
        } catch (_: Throwable) {
        }
        val listIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(listIntent)
            return true
        } catch (_: Throwable) {
        }
        return openAppDetailsSettings(context)
    }

    /** Opens HyperOS / MIUI PowerKeeper per-app battery mode ("No restrictions") or falls back to App Info. */
    fun openOemBatterySaver(context: Context): Boolean {
        val batteryIntent = resolveOemBatteryIntent(context)
        if (batteryIntent != null) {
            try {
                context.startActivity(batteryIntent)
                return true
            } catch (_: Throwable) {
            }
        }
        return requestIgnoreBatteryOptimizations(context)
    }

    /** Opens Xiaomi/HyperOS/OEM Autostart screen (or falls back to App Info -> Battery & Autostart). */
    fun openOemAutostartOrAppSettings(context: Context): Boolean {
        val oemIntent = resolveOemAutostartIntent(context)
        if (oemIntent != null) {
            try {
                context.startActivity(oemIntent)
                return true
            } catch (_: Throwable) {
            }
        }
        return openAppDetailsSettings(context)
    }

    fun openNotificationSettings(context: Context): Boolean {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            openAppDetailsSettings(context)
        }
    }

    fun openAppDetailsSettings(context: Context): Boolean {
        return try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}

/**
 * Re-initializes Watch Party notification channels, alarms, expedited presence sync,
 * and background service immediately after device reboot or app update.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (
            action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            val appCtx = context.applicationContext
            try {
                AppSettingsStore.init(appCtx)
            } catch (_: Throwable) {
            }
            try {
                RoomInviteNotifier.ensureChannel(appCtx)
            } catch (_: Throwable) {
            }
            if (action != Intent.ACTION_LOCKED_BOOT_COMPLETED) {
                try {
                    com.watchparty.app.core.keepalive.KeepAliveJobService.schedule(appCtx)
                    com.watchparty.app.core.keepalive.KeepAliveAlarm.schedule(appCtx, 5_000L)
                    com.watchparty.app.core.keepalive.PresenceService.start(appCtx)
                } catch (_: Throwable) {
                }
                try {
                    com.watchparty.app.core.sync.OutboxSyncWorker.enqueue(appCtx)
                    com.watchparty.app.core.sync.DeviceHeartbeatWorker.schedulePeriodic(appCtx)
                    com.watchparty.app.core.sync.DeviceHeartbeatWorker.runExpeditedNow(appCtx)
                    com.watchparty.app.core.push.FcmTokenManager.refreshAndSync(appCtx)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
