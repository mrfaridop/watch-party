package com.watchparty.app.core.keepalive

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Optional real-time background app detector using active ongoing notifications.
 * Only inspects package names of ongoing/foreground-service notifications — never reads
 * notification titles, messages, or senders.
 */
class LiveAppMonitorService : NotificationListenerService() {

    companion object {
        @Volatile
        private var instance: LiveAppMonitorService? = null

        fun isConnected(): Boolean = instance != null

        fun isAccessGranted(context: Context): Boolean {
            return try {
                val flat = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners",
                ).orEmpty()
                if (flat.isBlank()) return false
                val target = ComponentName(context, LiveAppMonitorService::class.java)
                val targetFlat = target.flattenToString()
                val targetShort = target.flattenToShortString()
                flat.split(":").any { it == targetFlat || it == targetShort }
            } catch (_: Throwable) {
                false
            }
        }

        fun openSettings(context: Context) {
            val candidates = mutableListOf<Intent>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                candidates.add(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
                        putExtra(
                            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                            ComponentName(context, LiveAppMonitorService::class.java).flattenToString(),
                        )
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
            }
            candidates.add(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
            candidates.add(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
            for (intent in candidates) {
                try {
                    context.startActivity(intent)
                    return
                } catch (_: Throwable) {
                    // Try next fallback intent.
                }
            }
        }

        /**
         * Returns package names of currently active ongoing/call/media/nav/download apps.
         * Never accesses notification content, titles, or messages.
         */
        fun getActiveOngoingPackages(): Set<String> {
            val svc = instance ?: return emptySet()
            return try {
                val list: Array<StatusBarNotification> = svc.activeNotifications ?: return emptySet()
                val out = LinkedHashSet<String>()
                for (sbn in list) {
                    val pkg = sbn.packageName ?: continue
                    val notif = sbn.notification ?: continue
                    val cat = notif.category
                    val isLiveRunning = sbn.isOngoing ||
                        (notif.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0 ||
                        cat == Notification.CATEGORY_CALL ||
                        cat == Notification.CATEGORY_TRANSPORT ||
                        cat == Notification.CATEGORY_NAVIGATION ||
                        cat == Notification.CATEGORY_PROGRESS ||
                        cat == Notification.CATEGORY_SERVICE
                    if (isLiveRunning) {
                        out.add(pkg)
                    }
                }
                out
            } catch (_: Throwable) {
                emptySet()
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) {
            instance = null
        }
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }
}
