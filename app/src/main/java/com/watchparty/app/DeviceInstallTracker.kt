package com.watchparty.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.watchparty.app.core.keepalive.LiveAppMonitorService
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class InstalledDeviceInfo(
    val installId: String,
    val uid: String,
    val email: String,
    val displayName: String,
    val deviceModel: String,
    val androidVersion: String,
    val appVersionName: String,
    val appVersionCode: Int,
    val lastSeenMs: Long,
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val bluetoothBatteryPercent: Int = -1,
    val bluetoothName: String = "",
    val callStatus: String = "",
    val callStatusSinceMs: Long = 0L,
    val cameraStatus: String = "",
    val cameraStatusSinceMs: Long = 0L,
    val screenState: String = "",
    val screenStateSinceMs: Long = 0L,
    val networkMode: String = "",
    val networkName: String = "",
    val networkType: String = "",
    val networkBars: Int = -1,
    val networkDbm: Int = 0,
    val networkRoaming: Boolean = false,
    val usageAccessGranted: Boolean = false,
    val notifAccessGranted: Boolean = false,
    val currentApp: String = "",
    val runningApps: List<String> = emptyList(),
    val appsUpdatedAtMs: Long = 0L,
    val refreshAppsAtMs: Long = 0L,
)

data class InstalledDevicesState(
    val loading: Boolean = false,
    val devices: List<InstalledDeviceInfo> = emptyList(),
    val error: String? = null,
    val lastLoadedAtMs: Long = 0L,
)

class DeviceInstallTracker(private val appContext: Context) {

    companion object {
        private const val TAG = "WatchPartyDeviceTrack"
        private const val COLLECTION = "deviceInstalls"
        private const val CHECKIN_MIN_INTERVAL_MS = 75_000L
        const val ONLINE_WINDOW_MS = 5 * 60_000L
        const val MAX_ADMIN_LIST_LIMIT = 100L
        private val SEMVER_REGEX = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+([\\-+][a-zA-Z0-9.]+)?$")
        private const val ACTION_BT_BATTERY_LEVEL_CHANGED =
            "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        private const val EXTRA_BT_BATTERY_LEVEL =
            "android.bluetooth.device.extra.BATTERY_LEVEL"
        private val CONTROL_CHARS_REGEX = Regex("[\\p{Cntrl}]")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private const val LIVE_STATE_LOOKBACK_MS = 2 * 60 * 60_000L
        private const val LIVE_FG_SVC_MAX_AGE_MS = 60 * 60_000L
        private const val LIVE_FG_SVC_WITH_NOTIF_MAX_AGE_MS = 10 * 60_000L
        private const val MAX_RUNNING_APPS = 8
        private val KNOWN_APP_LABELS = mapOf(
            "com.whatsapp" to "WhatsApp",
            "com.whatsapp.w4b" to "WhatsApp Business",
            "com.google.android.youtube" to "YouTube",
            "com.instagram.android" to "Instagram",
            "org.telegram.messenger" to "Telegram",
            "com.android.chrome" to "Chrome",
            "com.facebook.katana" to "Facebook",
            "com.facebook.orca" to "Messenger",
            "com.snapchat.android" to "Snapchat",
            "com.spotify.music" to "Spotify",
            "com.netflix.mediaclient" to "Netflix",
            "com.zhiliaoapp.musically" to "TikTok",
            "com.google.android.dialer" to "Phone",
            "com.android.dialer" to "Phone",
            "com.google.android.apps.messaging" to "Messages",
            "com.android.settings" to "Settings",
        )

        private data class CachedBtBattery(
            val address: String,
            val name: String,
            val batteryPercent: Int,
            val isAudio: Boolean,
            val updatedMs: Long,
        )

        private val btCacheLock = Any()
        private val btBatteryCache = LinkedHashMap<String, CachedBtBattery>()

        @Volatile
        private var btReceiverRegistered = false

        private val cameraMonitorLock = Any()
        private val busyCameraIds = ConcurrentHashMap.newKeySet<String>()
        @Volatile private var cameraMonitorRegistered = false
        @Volatile private var hasCameraHardware = true
        @Volatile private var cameraStateKnown = false
        @Volatile private var lastKnownCameraStatus = ""
        @Volatile private var onCameraStatusChangedListener: ((String) -> Unit)? = null
        private var cameraMonitorThread: HandlerThread? = null

        private const val TELEMETRY_CLOCK_PREFS = "wp_live_telemetry_clocks"
        private val telemetryClockLock = Any()
        private val callMonitorLock = Any()
        @Volatile private var callMonitorRegistered = false
        @Volatile private var lastKnownCallStatus = ""
        @Volatile private var onCallStatusChangedListener: ((String) -> Unit)? = null
        private var audioModeChangedListener: Any? = null

        private val networkMonitorLock = Any()
        @Volatile private var networkMonitorRegistered = false
        @Volatile private var lastKnownNetworkSig = ""
        @Volatile private var onNetworkStatusChangedListener: (() -> Unit)? = null
        @Volatile private var latestCellOverrideIs5g = false
        @Volatile private var latestCellCallbackBars = -1
        @Volatile private var latestCellCallbackDbm = 0
        private var registeredNetworkCallback: ConnectivityManager.NetworkCallback? = null
        private var registeredTelephonyCallback: Any? = null
        private var registeredTelephonyManager: TelephonyManager? = null

        fun setNetworkStatusChangeListener(
            context: Context,
            listener: (() -> Unit)?,
        ) {
            onNetworkStatusChangedListener = listener
            if (listener != null) {
                registerNetworkStatusMonitor(context)
            }
        }

        fun registerNetworkStatusMonitor(context: Context) {
            val appCtx = context.applicationContext ?: return
            synchronized(networkMonitorLock) {
                if (networkMonitorRegistered) return
                networkMonitorRegistered = true
                try {
                    val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    if (cm != null) {
                        val snap = readNetworkTelemetrySnapshotStatic(appCtx)
                        lastKnownNetworkSig = "${snap.mode}|${snap.name}|${snap.type}|${snap.bars}|${snap.roaming}"
                        val cb = object : ConnectivityManager.NetworkCallback() {
                            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                                notifyNetworkChangedIfNeeded(appCtx)
                            }

                            override fun onAvailable(network: Network) {
                                notifyNetworkChangedIfNeeded(appCtx)
                            }

                            override fun onLost(network: Network) {
                                notifyNetworkChangedIfNeeded(appCtx)
                            }
                        }
                        cm.registerDefaultNetworkCallback(cb)
                        registeredNetworkCallback = cb
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        registerTelephonyCallbackApi31(appCtx)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "Network monitor skipped: ${t.message}")
                }
            }
        }

        private fun notifyNetworkChangedIfNeeded(appCtx: Context) {
            val snap = readNetworkTelemetrySnapshotStatic(appCtx)
            val nextSig = "${snap.mode}|${snap.name}|${snap.type}|${snap.bars}|${snap.roaming}"
            if (nextSig != lastKnownNetworkSig) {
                lastKnownNetworkSig = nextSig
                onNetworkStatusChangedListener?.invoke()
            }
        }

        @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
        private fun registerTelephonyCallbackApi31(appCtx: Context) {
            try {
                val baseTm = appCtx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
                val subId = runCatching { SubscriptionManager.getDefaultDataSubscriptionId() }
                    .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                val tm = if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    runCatching { baseTm.createForSubscriptionId(subId) }.getOrDefault(baseTm)
                } else {
                    baseTm
                }
                val cb = object : TelephonyCallback(),
                    TelephonyCallback.DisplayInfoListener,
                    TelephonyCallback.SignalStrengthsListener {
                    override fun onDisplayInfoChanged(displayInfo: TelephonyDisplayInfo) {
                        val ov = displayInfo.overrideNetworkType
                        latestCellOverrideIs5g =
                            ov == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA ||
                            ov == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED
                        notifyNetworkChangedIfNeeded(appCtx)
                    }

                    override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                        latestCellCallbackBars = mapLevelToBars(signalStrength.level)
                        latestCellCallbackDbm = extractCellDbm(signalStrength)
                        notifyNetworkChangedIfNeeded(appCtx)
                    }
                }
                tm.registerTelephonyCallback(ContextCompat.getMainExecutor(appCtx), cb)
                registeredTelephonyManager = tm
                registeredTelephonyCallback = cb
            } catch (_: SecurityException) {
                // READ_BASIC_PHONE_STATE / carrier access unavailable on OEM: synchronous fallback still works.
            } catch (_: Throwable) {
            }
        }

        fun setCallStatusChangeListener(
            context: Context,
            listener: ((String) -> Unit)?,
        ) {
            onCallStatusChangedListener = listener
            if (listener != null) {
                registerCallStatusMonitor(context)
            }
        }

        fun registerCallStatusMonitor(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
            if (callMonitorRegistered) return
            val appCtx = context.applicationContext ?: return
            synchronized(callMonitorLock) {
                if (callMonitorRegistered) return
                try {
                    val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    if (am == null) {
                        callMonitorRegistered = true
                        return
                    }
                    lastKnownCallStatus = mapAudioModeToCallStatus(am.mode)
                    val modeListener = AudioManager.OnModeChangedListener { mode ->
                        if (!AppSettingsStore.shareCallStatusEnabledFlow.value) return@OnModeChangedListener
                        val next = mapAudioModeToCallStatus(mode)
                        val prev = lastKnownCallStatus
                        lastKnownCallStatus = next
                        if (prev != next) {
                            onCallStatusChangedListener?.invoke(next)
                        }
                    }
                    am.addOnModeChangedListener(ContextCompat.getMainExecutor(appCtx), modeListener)
                    audioModeChangedListener = modeListener
                    callMonitorRegistered = true
                } catch (t: Throwable) {
                    Log.w(TAG, "Call mode monitor skipped: ${t.message}")
                    callMonitorRegistered = true
                }
            }
        }

        private fun mapAudioModeToCallStatus(mode: Int): String = when (mode) {
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_RINGTONE,
            -> "sim"
            AudioManager.MODE_IN_COMMUNICATION -> {
                if (com.watchparty.app.core.voice.AdminLiveTalkManager.state.value.active) {
                    "idle"
                } else {
                    "voip"
                }
            }
            else -> "idle"
        }

        private fun resolveActiveSinceMs(
            appContext: Context,
            key: String,
            currentState: String,
            isActive: Boolean,
            nowMs: Long,
        ): Long {
            synchronized(telemetryClockLock) {
                val prefs = runCatching {
                    appContext.getSharedPreferences(TELEMETRY_CLOCK_PREFS, Context.MODE_PRIVATE)
                }.getOrNull() ?: return if (isActive) nowMs.coerceAtLeast(1L) else 0L
                val prevState = prefs.getString("${key}_state", "").orEmpty()
                val prevSince = prefs.getLong("${key}_since", 0L)
                if (!isActive) {
                    if (prevState.isNotEmpty() || prevSince > 0L) {
                        prefs.edit().remove("${key}_state").remove("${key}_since").apply()
                    }
                    return 0L
                }
                if (prevState == currentState && prevSince > 0L && prevSince <= nowMs + 60_000L) {
                    return prevSince
                }
                val stamped = nowMs.coerceAtLeast(1L)
                prefs.edit()
                    .putString("${key}_state", currentState)
                    .putLong("${key}_since", stamped)
                    .apply()
                return stamped
            }
        }

        private fun readScreenStateStatic(appContext: Context): String = runCatching {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                ?: return@runCatching ""
            if (!pm.isInteractive) return@runCatching "off"
            val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (km?.isKeyguardLocked == true) "locked" else "on"
        }.getOrDefault("")

        fun setCameraStatusChangeListener(
            context: Context,
            listener: ((String) -> Unit)?,
        ) {
            onCameraStatusChangedListener = listener
            if (listener != null) {
                registerCameraStatusMonitor(context)
            }
        }

        fun registerCameraStatusMonitor(context: Context) {
            if (cameraMonitorRegistered) return
            val appCtx = context.applicationContext ?: return
            synchronized(cameraMonitorLock) {
                if (cameraMonitorRegistered) return
                try {
                    val cm = appCtx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                    val ids = runCatching { cm?.cameraIdList }.getOrNull()
                    if (cm == null || ids == null || ids.isEmpty()) {
                        hasCameraHardware = false
                        cameraMonitorRegistered = true
                        return
                    }
                    hasCameraHardware = true
                    val thread = HandlerThread("wp-camera-monitor").apply {
                        isDaemon = true
                        start()
                    }
                    cameraMonitorThread = thread
                    val handler = Handler(thread.looper)
                    val callback = object : CameraManager.AvailabilityCallback() {
                        override fun onCameraAvailable(cameraId: String) {
                            busyCameraIds.remove(cameraId)
                            onCameraPoolUpdated()
                        }

                        override fun onCameraUnavailable(cameraId: String) {
                            busyCameraIds.add(cameraId)
                            onCameraPoolUpdated()
                        }
                    }
                    cm.registerAvailabilityCallback(callback, handler)
                    cameraMonitorRegistered = true
                } catch (t: Throwable) {
                    Log.w(TAG, "Camera monitor skipped: ${t.message}")
                    hasCameraHardware = false
                    cameraMonitorRegistered = true
                }
            }
        }

        private fun onCameraPoolUpdated() {
            cameraStateKnown = true
            val next = if (busyCameraIds.isNotEmpty()) "on" else "off"
            val prev = lastKnownCameraStatus
            lastKnownCameraStatus = next
            if (prev != next && (prev.isNotEmpty() || next == "on")) {
                onCameraStatusChangedListener?.invoke(next)
            }
        }

        private suspend fun readCameraStatusStatic(appContext: Context): String {
            if (!AppSettingsStore.shareCallStatusEnabledFlow.value) return ""
            registerCameraStatusMonitor(appContext)
            if (!hasCameraHardware) return ""
            if (!cameraStateKnown) {
                repeat(10) {
                    if (cameraStateKnown) return@repeat
                    delay(25L)
                }
            }
            return if (busyCameraIds.isNotEmpty()) "on" else "off"
        }

        private fun hasBluetoothConnectPermission(appContext: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.BLUETOOTH_CONNECT,
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        private fun sanitizeBluetoothName(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            return raw
                .replace(CONTROL_CHARS_REGEX, " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
                .take(40)
        }

        @Suppress("DEPRECATION")
        private fun extractBluetoothDevice(intent: Intent): BluetoothDevice? {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
            } catch (_: Throwable) {
                null
            }
        }

        @SuppressLint("MissingPermission")
        private fun readDeviceBatteryViaReflection(device: BluetoothDevice): Int {
            return try {
                val method = device.javaClass.getMethod("getBatteryLevel")
                val value = method.invoke(device) as? Int ?: -1
                if (value in 0..100) value else -1
            } catch (_: Throwable) {
                -1
            }
        }

        @SuppressLint("MissingPermission")
        private fun isBluetoothDeviceConnected(device: BluetoothDevice): Boolean {
            return try {
                val method = device.javaClass.getMethod("isConnected")
                (method.invoke(device) as? Boolean) == true
            } catch (_: Throwable) {
                false
            }
        }

        @SuppressLint("MissingPermission")
        fun registerBluetoothBatteryReceiver(context: Context) {
            if (btReceiverRegistered) return
            val appCtx = context.applicationContext ?: return
            synchronized(btCacheLock) {
                if (btReceiverRegistered) return
                try {
                    val filter = IntentFilter().apply {
                        addAction(ACTION_BT_BATTERY_LEVEL_CHANGED)
                        addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                        addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                        addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                    }
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(ctx: Context?, intent: Intent?) {
                            if (ctx == null || intent == null) return
                            try {
                                when (intent.action) {
                                    BluetoothAdapter.ACTION_STATE_CHANGED -> {
                                        val state = intent.getIntExtra(
                                            BluetoothAdapter.EXTRA_STATE,
                                            BluetoothAdapter.ERROR,
                                        )
                                        if (
                                            state == BluetoothAdapter.STATE_OFF ||
                                            state == BluetoothAdapter.STATE_TURNING_OFF
                                        ) {
                                            synchronized(btCacheLock) { btBatteryCache.clear() }
                                        }
                                    }

                                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                                        val device = extractBluetoothDevice(intent) ?: return
                                        val addr = runCatching { device.address }.getOrNull().orEmpty()
                                        if (addr.isNotBlank()) {
                                            synchronized(btCacheLock) { btBatteryCache.remove(addr) }
                                        }
                                    }

                                    ACTION_BT_BATTERY_LEVEL_CHANGED -> {
                                        if (!hasBluetoothConnectPermission(ctx)) return
                                        val device = extractBluetoothDevice(intent) ?: return
                                        val addr = runCatching { device.address }.getOrNull().orEmpty()
                                        if (addr.isBlank()) return
                                        val level = intent.getIntExtra(EXTRA_BT_BATTERY_LEVEL, -1)
                                        if (level in 0..100) {
                                            val name = runCatching { sanitizeBluetoothName(device.name) }.getOrDefault("")
                                            val isAudio = runCatching {
                                                device.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO
                                            }.getOrDefault(false)
                                            synchronized(btCacheLock) {
                                                btBatteryCache[addr] = CachedBtBattery(
                                                    address = addr,
                                                    name = name,
                                                    batteryPercent = level,
                                                    isAudio = isAudio,
                                                    updatedMs = System.currentTimeMillis(),
                                                )
                                            }
                                        } else {
                                            synchronized(btCacheLock) { btBatteryCache.remove(addr) }
                                        }
                                    }

                                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                                        if (!hasBluetoothConnectPermission(ctx)) return
                                        val device = extractBluetoothDevice(intent) ?: return
                                        val addr = runCatching { device.address }.getOrNull().orEmpty()
                                        if (addr.isBlank()) return
                                        val level = readDeviceBatteryViaReflection(device)
                                        if (level in 0..100) {
                                            val name = runCatching { sanitizeBluetoothName(device.name) }.getOrDefault("")
                                            val isAudio = runCatching {
                                                device.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO
                                            }.getOrDefault(false)
                                            synchronized(btCacheLock) {
                                                btBatteryCache[addr] = CachedBtBattery(
                                                    address = addr,
                                                    name = name,
                                                    batteryPercent = level,
                                                    isAudio = isAudio,
                                                    updatedMs = System.currentTimeMillis(),
                                                )
                                            }
                                        }
                                    }
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                    } else {
                        appCtx.registerReceiver(receiver, filter)
                    }
                    btReceiverRegistered = true
                } catch (t: Throwable) {
                    Log.w(TAG, "BT battery receiver registration skipped: ${t.message}")
                }
            }
        }

        /** Reads connected Bluetooth device battery % (0..100, or -1 if unavailable) and sanitized name. */
        @SuppressLint("MissingPermission")
        private fun readBluetoothBatterySnapshotStatic(appContext: Context): Pair<Int, String> {
            if (!hasBluetoothConnectPermission(appContext)) return -1 to ""
            return try {
                val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                val adapter = manager?.adapter ?: return -1 to ""
                if (!adapter.isEnabled) {
                    synchronized(btCacheLock) { btBatteryCache.clear() }
                    return -1 to ""
                }
                val bonded = try {
                    adapter.bondedDevices
                } catch (_: SecurityException) {
                    return -1 to ""
                } catch (_: Throwable) {
                    null
                } ?: return -1 to ""

                val nowMs = System.currentTimeMillis()
                val connectedAddrs = HashSet<String>()
                var bestAudio: CachedBtBattery? = null
                var bestOther: CachedBtBattery? = null

                for (device in bonded) {
                    val connected = isBluetoothDeviceConnected(device)
                    if (!connected) continue
                    val addr = runCatching { device.address }.getOrNull().orEmpty()
                    if (addr.isBlank()) continue
                    connectedAddrs.add(addr)

                    val directLevel = readDeviceBatteryViaReflection(device)
                    val devName = runCatching { sanitizeBluetoothName(device.name) }.getOrDefault("")
                    val isAudio = runCatching {
                        device.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO
                    }.getOrDefault(false)

                    val candidate = if (directLevel in 0..100) {
                        CachedBtBattery(
                            address = addr,
                            name = devName,
                            batteryPercent = directLevel,
                            isAudio = isAudio,
                            updatedMs = nowMs,
                        ).also { entry ->
                            synchronized(btCacheLock) { btBatteryCache[addr] = entry }
                        }
                    } else {
                        synchronized(btCacheLock) {
                            btBatteryCache[addr]?.let { cached ->
                                if (cached.name.isBlank() && devName.isNotBlank()) {
                                    cached.copy(name = devName, isAudio = cached.isAudio || isAudio)
                                } else {
                                    cached
                                }
                            }
                        }
                    } ?: continue

                    if (candidate.isAudio) {
                        if (bestAudio == null || candidate.updatedMs >= bestAudio.updatedMs) {
                            bestAudio = candidate
                        }
                    } else if (bestOther == null || candidate.updatedMs >= bestOther.updatedMs) {
                        bestOther = candidate
                    }
                }

                synchronized(btCacheLock) {
                    if (connectedAddrs.isEmpty()) {
                        btBatteryCache.clear()
                    } else {
                        val iter = btBatteryCache.keys.iterator()
                        while (iter.hasNext()) {
                            if (iter.next() !in connectedAddrs) iter.remove()
                        }
                    }
                }

                val chosen = bestAudio ?: bestOther ?: return -1 to ""
                chosen.batteryPercent.coerceIn(0, 100) to chosen.name
            } catch (_: SecurityException) {
                -1 to ""
            } catch (_: Throwable) {
                -1 to ""
            }
        }

        private fun readAppVersionStatic(appContext: Context): Pair<Int, String> {
            return try {
                val pm = appContext.packageManager
                val pkg = appContext.packageName
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.longVersionCode.toInt()
                } else {
                    @Suppress("DEPRECATION")
                    info.versionCode
                }.coerceIn(1, 1_000_000)
                val rawName = info.versionName?.trim().orEmpty()
                val safeName = if (SEMVER_REGEX.matches(rawName)) rawName.take(32) else "0.0.1"
                code to safeName
            } catch (_: Throwable) {
                1 to "0.0.1"
            }
        }

        private fun buildDeviceModelLabelStatic(): String {
            val mfg = Build.MANUFACTURER?.trim().orEmpty()
            val model = Build.MODEL?.trim().orEmpty()
            val combined = when {
                mfg.isBlank() && model.isBlank() -> "Android Device"
                mfg.isBlank() -> model
                model.isBlank() -> mfg
                model.startsWith(mfg, ignoreCase = true) -> model
                else -> "$mfg $model"
            }
            return combined
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
                .take(80)
                .ifBlank { "Android Device" }
        }

        private fun buildAndroidVersionLabelStatic(): String {
            val rel = Build.VERSION.RELEASE?.trim().orEmpty().ifBlank { "?" }
            return "Android $rel (SDK ${Build.VERSION.SDK_INT})".take(32)
        }

        /** Reads battery % (0..100, or -1 if unavailable) and charging state without extra permissions. */
        private fun readBatterySnapshotStatic(appContext: Context): Pair<Int, Boolean> {
            return try {
                val sticky = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                val stickyPct = if (level >= 0 && scale > 0) {
                    ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
                } else {
                    -1
                }
                val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                val plugged = sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
                val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL ||
                    plugged != 0
                val finalPct = if (stickyPct in 0..100) {
                    stickyPct
                } else {
                    val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                    val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                    if (cap in 0..100) cap else -1
                }
                finalPct to charging
            } catch (_: Throwable) {
                -1 to false
            }
        }

        /** Generic busy state from AudioManager only (no third-party app names or extra permissions). */
        private fun readCallStatusStatic(appContext: Context): String {
            if (!AppSettingsStore.shareCallStatusEnabledFlow.value) return ""
            return try {
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return "idle"
                mapAudioModeToCallStatus(am.mode)
            } catch (_: Throwable) {
                "idle"
            }
        }

        private data class NetworkTelemetrySnapshot(
            val mode: String = "",
            val name: String = "",
            val type: String = "",
            val bars: Int = -1,
            val dbm: Int = 0,
            val roaming: Boolean = false,
        )

        private fun mapWifiRssiToBars(rssi: Int): Int = when {
            rssi >= -55 -> 4
            rssi >= -67 -> 3
            rssi >= -79 -> 2
            else -> 1
        }

        private fun mapLevelToBars(level: Int): Int = when {
            level <= 0 -> 1
            level >= 4 -> 4
            else -> level
        }

        private fun extractCellDbm(ss: SignalStrength?): Int {
            if (ss == null) return 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                for (css in ss.cellSignalStrengths) {
                    val d = css.dbm
                    if (d in -160..-1) return d
                }
            }
            return 0
        }

        private fun sanitizeNetworkLabel(raw: String?, maxLen: Int): String {
            if (raw.isNullOrBlank()) return ""
            return raw
                .replace(CONTROL_CHARS_REGEX, " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
                .take(maxLen)
        }

        private fun cleanCarrierLabel(raw: String?): String {
            var s = sanitizeNetworkLabel(raw, 32)
            if (s.isBlank()) return ""
            s = s
                .replace(Regex("(?i)^IND[-\\s]+"), "")
                .replace(Regex("(?i)\\s+(?:2G|3G|4G|5G|LTE)$"), "")
                .trim()
            return when {
                s.equals("JIO", ignoreCase = true) || s.equals("RJIO", ignoreCase = true) -> "Jio"
                s.equals("AIRTEL", ignoreCase = true) -> "Airtel"
                s.equals("VI", ignoreCase = true) || s.equals("VI INDIA", ignoreCase = true) -> "Vi"
                else -> s.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }.take(32)
            }
        }

        private fun mapDataNetworkType(dataType: Int): String = when (dataType) {
            TelephonyManager.NETWORK_TYPE_NR -> "5G"
            TelephonyManager.NETWORK_TYPE_LTE -> if (latestCellOverrideIs5g) "5G" else "4G"
            TelephonyManager.NETWORK_TYPE_UMTS,
            TelephonyManager.NETWORK_TYPE_EVDO_0,
            TelephonyManager.NETWORK_TYPE_EVDO_A,
            TelephonyManager.NETWORK_TYPE_HSDPA,
            TelephonyManager.NETWORK_TYPE_HSUPA,
            TelephonyManager.NETWORK_TYPE_HSPA,
            TelephonyManager.NETWORK_TYPE_EVDO_B,
            TelephonyManager.NETWORK_TYPE_EHRPD,
            TelephonyManager.NETWORK_TYPE_HSPAP,
            TelephonyManager.NETWORK_TYPE_TD_SCDMA,
            -> "3G"
            TelephonyManager.NETWORK_TYPE_GPRS,
            TelephonyManager.NETWORK_TYPE_EDGE,
            TelephonyManager.NETWORK_TYPE_CDMA,
            TelephonyManager.NETWORK_TYPE_1xRTT,
            TelephonyManager.NETWORK_TYPE_IDEN,
            TelephonyManager.NETWORK_TYPE_GSM,
            -> "2G"
            else -> if (latestCellOverrideIs5g) "5G" else "Mobile"
        }

        @SuppressLint("MissingPermission")
        private fun readNetworkTelemetrySnapshotStatic(appContext: Context): NetworkTelemetrySnapshot {
            return try {
                val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return NetworkTelemetrySnapshot()
                val activeNet = cm.activeNetwork ?: return NetworkTelemetrySnapshot()
                val caps = cm.getNetworkCapabilities(activeNet) ?: return NetworkTelemetrySnapshot()

                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    val wifiInfoFromCaps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        caps.transportInfo as? WifiInfo
                    } else {
                        null
                    }
                    val wm = appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    @Suppress("DEPRECATION")
                    val wifiInfo = wifiInfoFromCaps ?: runCatching { wm?.connectionInfo }.getOrNull()
                    val capSignal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        caps.signalStrength.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED && it in -127..-1 } ?: 0
                    } else {
                        0
                    }
                    val rssi = when {
                        capSignal in -127..-1 -> capSignal
                        wifiInfo != null && wifiInfo.rssi in -126..-1 -> wifiInfo.rssi
                        else -> 0
                    }
                    val rawSsid = wifiInfo?.ssid?.trim()?.removePrefix("\"")?.removeSuffix("\"").orEmpty()
                    val safeName = if (
                        rawSsid.isNotBlank() &&
                        !rawSsid.equals("<unknown ssid>", ignoreCase = true) &&
                        !rawSsid.equals("0x", ignoreCase = true)
                    ) {
                        sanitizeNetworkLabel(rawSsid, 32).ifBlank { "Wi-Fi" }
                    } else {
                        "Wi-Fi"
                    }
                    val bars = if (rssi in -127..-1) mapWifiRssiToBars(rssi) else 3
                    return NetworkTelemetrySnapshot(
                        mode = "wifi",
                        name = safeName,
                        type = "Wi-Fi",
                        bars = bars,
                        dbm = rssi,
                        roaming = false,
                    )
                }

                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    val baseTm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                    val dataSubId = runCatching { SubscriptionManager.getDefaultDataSubscriptionId() }
                        .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                    val tm = if (baseTm != null && dataSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                        runCatching { baseTm.createForSubscriptionId(dataSubId) }.getOrDefault(baseTm)
                    } else {
                        baseTm
                    }
                    val carrierRaw = runCatching { tm?.simOperatorName }.getOrNull().orEmpty()
                        .ifBlank { runCatching { tm?.networkOperatorName }.getOrNull().orEmpty() }
                    val carrierName = cleanCarrierLabel(carrierRaw).ifBlank { "SIM" }

                    val dataType = try {
                        tm?.dataNetworkType ?: TelephonyManager.NETWORK_TYPE_UNKNOWN
                    } catch (_: SecurityException) {
                        TelephonyManager.NETWORK_TYPE_UNKNOWN
                    } catch (_: Throwable) {
                        TelephonyManager.NETWORK_TYPE_UNKNOWN
                    }
                    val netTypeLabel = mapDataNetworkType(dataType)

                    val directSs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        runCatching { tm?.signalStrength }.getOrNull()
                    } else {
                        null
                    }
                    val ssDbm = extractCellDbm(directSs)
                    val capDbm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        caps.signalStrength.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED && it in -160..-1 } ?: 0
                    } else {
                        0
                    }
                    val finalDbm = when {
                        ssDbm in -160..-1 -> ssDbm
                        latestCellCallbackDbm in -160..-1 -> latestCellCallbackDbm
                        capDbm in -160..-1 -> capDbm
                        else -> 0
                    }
                    val finalBars = when {
                        directSs != null -> mapLevelToBars(directSs.level)
                        latestCellCallbackBars in 1..4 -> latestCellCallbackBars
                        else -> 3
                    }
                    val roaming = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) ||
                        runCatching { tm?.isNetworkRoaming == true }.getOrDefault(false)

                    return NetworkTelemetrySnapshot(
                        mode = "mobile",
                        name = carrierName,
                        type = netTypeLabel,
                        bars = finalBars,
                        dbm = finalDbm,
                        roaming = roaming,
                    )
                }

                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    return NetworkTelemetrySnapshot(
                        mode = "other",
                        name = "Ethernet",
                        type = "Wired",
                        bars = 4,
                        dbm = 0,
                        roaming = false,
                    )
                }

                NetworkTelemetrySnapshot()
            } catch (_: Throwable) {
                NetworkTelemetrySnapshot()
            }
        }

        private fun sanitizeAppLabel(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            return raw
                .replace(CONTROL_CHARS_REGEX, " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
                .take(40)
        }

        fun hasUsageAccessPermission(context: Context): Boolean {
            return try {
                val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    appOps.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        context.packageName,
                    )
                } else {
                    @Suppress("DEPRECATION")
                    appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        context.packageName,
                    )
                }
                when (mode) {
                    AppOpsManager.MODE_ALLOWED -> true
                    AppOpsManager.MODE_DEFAULT -> ContextCompat.checkSelfPermission(
                        context,
                        "android.permission.PACKAGE_USAGE_STATS",
                    ) == PackageManager.PERMISSION_GRANTED
                    else -> false
                }
            } catch (_: Throwable) {
                false
            }
        }

        fun openUsageAccessSettings(context: Context) {
            val pkgUri = Uri.fromParts("package", context.packageName, null)
            val candidates = listOf(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                    data = pkgUri
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = pkgUri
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

        private fun isLauncherPackage(pkg: String): Boolean {
            val low = pkg.lowercase()
            return low == "com.miui.home" ||
                low == "com.transsion.hilauncher" ||
                low == "com.transsion.xoslauncher" ||
                low.contains(".launcher")
        }

        private fun isTransientSystemPackage(pkg: String): Boolean {
            if (pkg.isBlank() || pkg == "android") return true
            val low = pkg.lowercase()
            return low == "com.android.systemui" ||
                low.contains("permissioncontroller") ||
                low.contains("inputmethod") ||
                low.endsWith(".honeyboard")
        }

        private fun isIgnoredBackgroundPackage(pkg: String, selfPkg: String): Boolean {
            if (pkg.isBlank() || pkg == selfPkg || pkg == "android") return true
            return isLauncherPackage(pkg) || isTransientSystemPackage(pkg)
        }

        private data class LiveAppsSnapshot(
            val usageAccessGranted: Boolean,
            val notifAccessGranted: Boolean,
            val currentApp: String,
            val runningApps: List<String>,
            val capturedAtMs: Long,
        )

        private fun resolveAppLabel(pm: PackageManager, pkg: String): String {
            try {
                val ai = pm.getApplicationInfo(pkg, 0)
                val label = sanitizeAppLabel(pm.getApplicationLabel(ai)?.toString())
                if (label.isNotEmpty() && label != pkg) return label
            } catch (_: Throwable) {
                // Fall back to known map or prettified package name.
            }
            KNOWN_APP_LABELS[pkg]?.let { return sanitizeAppLabel(it) }
            val tail = pkg.substringAfterLast('.').trim()
            if (tail.isBlank()) return ""
            return sanitizeAppLabel(tail.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() })
        }

        /**
         * Reads real-time on-screen app + currently active background apps.
         * - On-screen app: exact live foreground Activity via UsageEvents (ACTIVITY_RESUMED vs PAUSED/STOPPED).
         * - Background running apps: active ongoing notifications (LiveAppMonitorService, if granted)
         *   and live foreground services (FOREGROUND_SERVICE_START without STOP).
         * Never includes stale 30-min closed app history.
         */
        private fun readLiveRunningAppsStatic(appContext: Context): LiveAppsSnapshot {
            val capturedAt = ServerClock.nowMs()
            if (!AppSettingsStore.shareCallStatusEnabledFlow.value) {
                return LiveAppsSnapshot(false, false, "", emptyList(), 0L)
            }
            val usageGranted = hasUsageAccessPermission(appContext)
            val notifGranted = LiveAppMonitorService.isAccessGranted(appContext)
            val notifLiveConnected = notifGranted && LiveAppMonitorService.isConnected()
            if (!usageGranted && !notifGranted) {
                return LiveAppsSnapshot(false, false, "", emptyList(), 0L)
            }

            val selfPkg = appContext.packageName
            val pm = appContext.packageManager
            val nowLocal = System.currentTimeMillis()
            val screenOn = runCatching {
                (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
            }.getOrDefault(true)

            var currentFgPkg = ""
            val activeFgSvc = HashMap<String, Long>()

            if (usageGranted) {
                try {
                    val usm = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                    if (usm != null) {
                        val start = (nowLocal - LIVE_STATE_LOOKBACK_MS).coerceAtLeast(0L)
                        val events = usm.queryEvents(start, nowLocal)
                        if (events != null) {
                            val event = UsageEvents.Event()
                            val resumedAt = HashMap<String, Long>()
                            val closedAt = HashMap<String, Long>()
                            var latestScreenOffMs = 0L
                            var latestFgResumeMs = 0L
                            var latestFgCandidate = ""

                            val resumedType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                UsageEvents.Event.ACTIVITY_RESUMED
                            } else {
                                @Suppress("DEPRECATION")
                                UsageEvents.Event.MOVE_TO_FOREGROUND
                            }
                            val pausedType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                UsageEvents.Event.ACTIVITY_PAUSED
                            } else {
                                @Suppress("DEPRECATION")
                                UsageEvents.Event.MOVE_TO_BACKGROUND
                            }

                            while (events.hasNextEvent()) {
                                events.getNextEvent(event)
                                val type = event.eventType
                                val ts = event.timeStamp
                                val pkg = event.packageName.orEmpty()

                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                                    (type == UsageEvents.Event.DEVICE_SHUTDOWN || type == UsageEvents.Event.DEVICE_STARTUP)
                                ) {
                                    resumedAt.clear()
                                    closedAt.clear()
                                    activeFgSvc.clear()
                                    latestFgCandidate = ""
                                    latestFgResumeMs = 0L
                                    continue
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                                    type == UsageEvents.Event.SCREEN_NON_INTERACTIVE
                                ) {
                                    latestScreenOffMs = ts
                                    continue
                                }

                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    if (type == UsageEvents.Event.FOREGROUND_SERVICE_START && pkg.isNotBlank()) {
                                        if (!isIgnoredBackgroundPackage(pkg, selfPkg)) {
                                            activeFgSvc[pkg] = ts
                                        }
                                        continue
                                    }
                                    if (type == UsageEvents.Event.FOREGROUND_SERVICE_STOP && pkg.isNotBlank()) {
                                        val prevStart = activeFgSvc[pkg] ?: 0L
                                        if (ts >= prevStart) {
                                            activeFgSvc.remove(pkg)
                                        }
                                        continue
                                    }
                                }

                                if (pkg.isBlank() || isTransientSystemPackage(pkg)) continue

                                if (type == resumedType) {
                                    resumedAt[pkg] = ts
                                    if (ts >= latestFgResumeMs) {
                                        latestFgResumeMs = ts
                                        latestFgCandidate = if (isLauncherPackage(pkg)) "" else pkg
                                    }
                                } else if (type == pausedType ||
                                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && type == UsageEvents.Event.ACTIVITY_STOPPED)
                                ) {
                                    val prevClosed = closedAt[pkg] ?: 0L
                                    if (ts > prevClosed) {
                                        closedAt[pkg] = ts
                                    }
                                }
                            }

                            if (screenOn && latestFgCandidate.isNotBlank() && latestFgResumeMs >= latestScreenOffMs) {
                                val rTs = resumedAt[latestFgCandidate] ?: 0L
                                val cTs = closedAt[latestFgCandidate] ?: 0L
                                if (rTs >= cTs) {
                                    currentFgPkg = latestFgCandidate
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {
                    // Leave usage-based values empty on OEM errors; notification listener may still populate live apps.
                }
            }

            val currentAppLabel = if (currentFgPkg.isNotBlank()) {
                resolveAppLabel(pm, currentFgPkg)
            } else {
                ""
            }

            val liveBgPkgs = ArrayList<String>()
            val seenPkgs = HashSet<String>()
            if (notifLiveConnected) {
                for (pkg in LiveAppMonitorService.getActiveOngoingPackages()) {
                    if (isIgnoredBackgroundPackage(pkg, selfPkg) || pkg == currentFgPkg) continue
                    if (seenPkgs.add(pkg)) {
                        liveBgPkgs.add(pkg)
                    }
                }
            }

            val maxFgSvcAge = if (notifLiveConnected) LIVE_FG_SVC_WITH_NOTIF_MAX_AGE_MS else LIVE_FG_SVC_MAX_AGE_MS
            val freshFgSvcs = activeFgSvc.entries
                .filter { (pkg, startTs) ->
                    !isIgnoredBackgroundPackage(pkg, selfPkg) &&
                        pkg != currentFgPkg &&
                        (nowLocal - startTs) in 0..maxFgSvcAge
                }
                .sortedByDescending { it.value }
            for ((pkg, _) in freshFgSvcs) {
                if (seenPkgs.add(pkg)) {
                    liveBgPkgs.add(pkg)
                }
            }

            val seenLabels = HashSet<String>()
            val outLabels = ArrayList<String>(MAX_RUNNING_APPS)
            val currentLabelLower = currentAppLabel.lowercase()
            for (pkg in liveBgPkgs) {
                val label = resolveAppLabel(pm, pkg)
                if (label.isEmpty()) continue
                val key = label.lowercase()
                if (key == currentLabelLower) continue
                if (seenLabels.add(key)) {
                    outLabels.add(label)
                    if (outLabels.size >= MAX_RUNNING_APPS) break
                }
            }

            return LiveAppsSnapshot(
                usageAccessGranted = usageGranted,
                notifAccessGranted = notifGranted,
                currentApp = currentAppLabel,
                runningApps = outLabels,
                capturedAtMs = capturedAt,
            )
        }

        @SuppressLint("HardwareIds")
        private suspend fun resolveStableDeviceKeyStatic(appContext: Context): String {
            val rawAndroidId = runCatching {
                Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
            }.getOrNull().orEmpty()
                .replace(Regex("[^a-zA-Z0-9_\\-]"), "")
                .take(20)
            if (rawAndroidId.length >= 8 && rawAndroidId != "9774d56d682e549c") {
                return rawAndroidId
            }
            return AppSettingsStore.getOrCreateInstallId(appContext)
                .replace(Regex("[^a-zA-Z0-9_\\-]"), "")
                .take(20)
                .ifBlank { "device" }
        }

        suspend fun resolveDeviceDocIdStatic(appContext: Context, uid: String): String {
            val deviceKey = resolveStableDeviceKeyStatic(appContext)
            val uidClean = uid
                .replace(Regex("[^a-zA-Z0-9_\\-]"), "")
                .take(40)
                .ifBlank { "u" }
            return "${uidClean}_${deviceKey}".take(64)
        }

        private suspend fun upsertDeviceInstallRecord(
            docRef: DocumentReference,
            createPayload: Map<String, Any>,
            updatePayload: Map<String, Any>,
            baseCreatePayload: Map<String, Any>,
            baseUpdatePayload: Map<String, Any>,
            hasOptionalTelemetry: Boolean,
        ) {
            // Always try update() first: avoids an unnecessary pre-read and prevents
            // stale offline cache from misreporting an existing document as missing
            // (which would violate firstSeenAt immutability on set()).
            val docDefinitelyMissing = try {
                docRef.update(updatePayload).await()
                return
            } catch (fe: FirebaseFirestoreException) {
                if (
                    fe.code != FirebaseFirestoreException.Code.NOT_FOUND &&
                    fe.code != FirebaseFirestoreException.Code.PERMISSION_DENIED
                ) {
                    throw fe
                }
                fe.code == FirebaseFirestoreException.Code.NOT_FOUND
            }

            // When a device record was deleted, Firestore evaluates allow update on null resource
            // and returns PERMISSION_DENIED (not NOT_FOUND). Try full createPayload before trimmed
            // updates so removed devices immediately re-register under allow create, while existing
            // docs blocked by older rules reject set() on firstSeenAt and fall back to trimmed updates.
            val noTimerCreatePayload = HashMap(createPayload).apply {
                remove("callStatusSinceMs")
                remove("cameraStatusSinceMs")
                remove("screenState")
                remove("screenStateSinceMs")
            }
            val noTimerUpdatePayload = HashMap(updatePayload).apply {
                remove("callStatusSinceMs")
                remove("cameraStatusSinceMs")
                remove("screenState")
                remove("screenStateSinceMs")
            }
            val attempts = buildList<Pair<Boolean, Map<String, Any>>> {
                add(true to createPayload)
                if (!docDefinitelyMissing && noTimerUpdatePayload.size != updatePayload.size) {
                    add(false to noTimerUpdatePayload)
                }
                if (noTimerCreatePayload.size != createPayload.size) {
                    add(true to noTimerCreatePayload)
                }
                if (hasOptionalTelemetry) {
                    if (!docDefinitelyMissing) {
                        add(false to baseUpdatePayload)
                    }
                    add(true to baseCreatePayload)
                }
            }
            var lastError: FirebaseFirestoreException? = null
            for ((isCreate, payload) in attempts) {
                try {
                    if (isCreate) docRef.set(payload).await() else docRef.update(payload).await()
                    return
                } catch (err: FirebaseFirestoreException) {
                    if (
                        err.code != FirebaseFirestoreException.Code.NOT_FOUND &&
                        err.code != FirebaseFirestoreException.Code.PERMISSION_DENIED
                    ) {
                        throw err
                    }
                    lastError = err
                }
            }
            if (lastError != null) throw lastError
        }

        suspend fun checkInNow(
            appContext: Context,
            firestore: FirebaseFirestore,
            auth: FirebaseAuth,
            displayNameOverride: String = "",
            force: Boolean = false,
        ): Boolean {
            val user = auth.currentUser ?: return false
            val email = user.email?.trim()?.lowercase().orEmpty()
            if (email.isBlank() || user.uid.isBlank()) return false
            return try {
                AppSettingsStore.awaitLoaded()
                val (verCode, verName) = readAppVersionStatic(appContext)
                val safeName = displayNameOverride.trim()
                    .ifBlank { AppSettingsStore.getSavedName(appContext).trim() }
                    .ifBlank { user.displayName?.trim().orEmpty() }
                    .ifBlank { email.substringBefore("@") }
                    .take(48)
                    .ifBlank { "User" }
                val deviceModel = buildDeviceModelLabelStatic()
                val androidVer = buildAndroidVersionLabelStatic()
                val (batteryPct, isCharging) = readBatterySnapshotStatic(appContext)
                val (btBatteryPct, btName) = readBluetoothBatterySnapshotStatic(appContext)
                val callStatus = readCallStatusStatic(appContext)
                val cameraStatus = readCameraStatusStatic(appContext)
                val screenState = readScreenStateStatic(appContext)
                val netSnap = readNetworkTelemetrySnapshotStatic(appContext)
                val liveApps = readLiveRunningAppsStatic(appContext)
                val now = ServerClock.nowMs()
                val localNow = System.currentTimeMillis()
                // Keep battery out of sig so it rides along on existing check-ins with zero extra writes.
                val sig = "${user.uid}|$verCode|$verName|$safeName"

                if (!force) {
                    val (lastMs, lastSig) = AppSettingsStore.getLastCheckin(appContext)
                    if (lastSig == sig && (localNow - lastMs) in 0 until CHECKIN_MIN_INTERVAL_MS) {
                        return true
                    }
                }

                val docId = resolveDeviceDocIdStatic(appContext, user.uid)
                val docRef = firestore.collection(COLLECTION).document(docId)

                val baseCreatePayload = hashMapOf<String, Any>(
                    "installId" to docId,
                    "uid" to user.uid,
                    "email" to email,
                    "displayName" to safeName,
                    "deviceModel" to deviceModel,
                    "androidVersion" to androidVer,
                    "appVersionName" to verName,
                    "appVersionCode" to verCode,
                    "lastSeenMs" to now,
                    "firstSeenAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                val baseUpdatePayload = hashMapOf<String, Any>(
                    "displayName" to safeName,
                    "deviceModel" to deviceModel,
                    "androidVersion" to androidVer,
                    "appVersionName" to verName,
                    "appVersionCode" to verCode,
                    "lastSeenMs" to now,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                val createPayload = HashMap(baseCreatePayload)
                val updatePayload = HashMap(baseUpdatePayload)
                val hasBatteryFields = batteryPct in 0..100
                if (hasBatteryFields) {
                    createPayload["batteryPercent"] = batteryPct
                    createPayload["isCharging"] = isCharging
                    updatePayload["batteryPercent"] = batteryPct
                    updatePayload["isCharging"] = isCharging
                }
                val hasBtBattery = btBatteryPct in 0..100
                if (hasBtBattery) {
                    createPayload["bluetoothBatteryPercent"] = btBatteryPct
                    updatePayload["bluetoothBatteryPercent"] = btBatteryPct
                    if (btName.isNotEmpty()) {
                        createPayload["bluetoothName"] = btName
                        updatePayload["bluetoothName"] = btName
                    } else {
                        updatePayload["bluetoothName"] = FieldValue.delete()
                    }
                } else {
                    updatePayload["bluetoothBatteryPercent"] = FieldValue.delete()
                    updatePayload["bluetoothName"] = FieldValue.delete()
                }
                val sharingCallStatus = AppSettingsStore.shareCallStatusEnabledFlow.value
                val callSinceMs = if (sharingCallStatus && (callStatus == "sim" || callStatus == "voip")) {
                    resolveActiveSinceMs(appContext, "call", callStatus, isActive = true, nowMs = now)
                } else {
                    resolveActiveSinceMs(appContext, "call", "", isActive = false, nowMs = now)
                }
                val cameraSinceMs = if (sharingCallStatus && cameraStatus == "on") {
                    resolveActiveSinceMs(appContext, "cam", cameraStatus, isActive = true, nowMs = now)
                } else {
                    resolveActiveSinceMs(appContext, "cam", "", isActive = false, nowMs = now)
                }
                val screenStateSinceMs = if (screenState.isNotEmpty()) {
                    resolveActiveSinceMs(appContext, "screen", screenState, isActive = true, nowMs = now)
                } else {
                    resolveActiveSinceMs(appContext, "screen", "", isActive = false, nowMs = now)
                }
                val hasOptionalTelemetry = hasBatteryFields ||
                    hasBtBattery ||
                    callStatus.isNotEmpty() ||
                    cameraStatus.isNotEmpty() ||
                    screenState.isNotEmpty() ||
                    netSnap.mode.isNotEmpty() ||
                    sharingCallStatus ||
                    liveApps.currentApp.isNotEmpty() ||
                    liveApps.runningApps.isNotEmpty()
                if (callStatus.isNotEmpty()) {
                    createPayload["callStatus"] = callStatus
                    updatePayload["callStatus"] = callStatus
                } else {
                    updatePayload["callStatus"] = FieldValue.delete()
                }
                if (callSinceMs > 0L) {
                    createPayload["callStatusSinceMs"] = callSinceMs
                    updatePayload["callStatusSinceMs"] = callSinceMs
                } else {
                    updatePayload["callStatusSinceMs"] = FieldValue.delete()
                }
                if (cameraStatus.isNotEmpty()) {
                    createPayload["cameraStatus"] = cameraStatus
                    updatePayload["cameraStatus"] = cameraStatus
                } else {
                    updatePayload["cameraStatus"] = FieldValue.delete()
                }
                if (cameraSinceMs > 0L) {
                    createPayload["cameraStatusSinceMs"] = cameraSinceMs
                    updatePayload["cameraStatusSinceMs"] = cameraSinceMs
                } else {
                    updatePayload["cameraStatusSinceMs"] = FieldValue.delete()
                }
                if (screenState.isNotEmpty()) {
                    createPayload["screenState"] = screenState
                    updatePayload["screenState"] = screenState
                } else {
                    updatePayload["screenState"] = FieldValue.delete()
                }
                if (screenStateSinceMs > 0L) {
                    createPayload["screenStateSinceMs"] = screenStateSinceMs
                    updatePayload["screenStateSinceMs"] = screenStateSinceMs
                } else {
                    updatePayload["screenStateSinceMs"] = FieldValue.delete()
                }
                if (netSnap.mode.isNotEmpty()) {
                    createPayload["networkMode"] = netSnap.mode
                    updatePayload["networkMode"] = netSnap.mode
                    if (netSnap.name.isNotEmpty()) {
                        createPayload["networkName"] = netSnap.name
                        updatePayload["networkName"] = netSnap.name
                    } else {
                        updatePayload["networkName"] = FieldValue.delete()
                    }
                    if (netSnap.type.isNotEmpty()) {
                        createPayload["networkType"] = netSnap.type
                        updatePayload["networkType"] = netSnap.type
                    } else {
                        updatePayload["networkType"] = FieldValue.delete()
                    }
                    if (netSnap.bars in 0..4) {
                        createPayload["networkBars"] = netSnap.bars
                        updatePayload["networkBars"] = netSnap.bars
                    } else {
                        updatePayload["networkBars"] = FieldValue.delete()
                    }
                    if (netSnap.dbm in -160..0 && netSnap.dbm != 0) {
                        createPayload["networkDbm"] = netSnap.dbm
                        updatePayload["networkDbm"] = netSnap.dbm
                    } else {
                        updatePayload["networkDbm"] = FieldValue.delete()
                    }
                    createPayload["networkRoaming"] = netSnap.roaming
                    updatePayload["networkRoaming"] = netSnap.roaming
                } else {
                    updatePayload["networkMode"] = FieldValue.delete()
                    updatePayload["networkName"] = FieldValue.delete()
                    updatePayload["networkType"] = FieldValue.delete()
                    updatePayload["networkBars"] = FieldValue.delete()
                    updatePayload["networkDbm"] = FieldValue.delete()
                    updatePayload["networkRoaming"] = FieldValue.delete()
                }
                if (sharingCallStatus) {
                    createPayload["usageAccessGranted"] = liveApps.usageAccessGranted
                    updatePayload["usageAccessGranted"] = liveApps.usageAccessGranted
                    createPayload["notifAccessGranted"] = liveApps.notifAccessGranted
                    updatePayload["notifAccessGranted"] = liveApps.notifAccessGranted
                } else {
                    updatePayload["usageAccessGranted"] = FieldValue.delete()
                    updatePayload["notifAccessGranted"] = FieldValue.delete()
                }
                if (sharingCallStatus && liveApps.currentApp.isNotEmpty()) {
                    createPayload["currentApp"] = liveApps.currentApp
                    updatePayload["currentApp"] = liveApps.currentApp
                } else {
                    updatePayload["currentApp"] = FieldValue.delete()
                }
                if (sharingCallStatus && liveApps.runningApps.isNotEmpty()) {
                    createPayload["runningApps"] = liveApps.runningApps
                    updatePayload["runningApps"] = liveApps.runningApps
                } else {
                    updatePayload["runningApps"] = FieldValue.delete()
                }
                if (sharingCallStatus && liveApps.capturedAtMs > 0L) {
                    createPayload["appsUpdatedAtMs"] = liveApps.capturedAtMs
                    updatePayload["appsUpdatedAtMs"] = liveApps.capturedAtMs
                } else {
                    updatePayload["appsUpdatedAtMs"] = FieldValue.delete()
                }

                upsertDeviceInstallRecord(
                    docRef = docRef,
                    createPayload = createPayload,
                    updatePayload = updatePayload,
                    baseCreatePayload = baseCreatePayload,
                    baseUpdatePayload = baseUpdatePayload,
                    hasOptionalTelemetry = hasOptionalTelemetry,
                )
                AppSettingsStore.recordCheckin(appContext, localNow, sig)
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "checkInNow failed: ${t.message}")
                false
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var adminListener: ListenerRegistration? = null
    private var listeningUid: String? = null

    private val _state = MutableStateFlow(InstalledDevicesState())
    val state: StateFlow<InstalledDevicesState> = _state.asStateFlow()

    private fun parseDevices(snap: QuerySnapshot): List<InstalledDeviceInfo> {
        return snap.documents.mapNotNull { doc ->
            val id = doc.getString("installId")?.takeIf { it.isNotBlank() } ?: doc.id
            val uid = doc.getString("uid").orEmpty()
            val email = doc.getString("email").orEmpty()
            val name = doc.getString("displayName")?.takeIf { it.isNotBlank() } ?: "User"
            val model = doc.getString("deviceModel")?.takeIf { it.isNotBlank() } ?: "Android Device"
            val os = doc.getString("androidVersion")?.takeIf { it.isNotBlank() } ?: "Android"
            val verName = doc.getString("appVersionName")?.takeIf { it.isNotBlank() } ?: "?"
            val verCode = (doc.getLong("appVersionCode") ?: 0L).toInt()
            val serverUpdatedMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L
            val rawLastSeen = doc.getLong("lastSeenMs") ?: 0L
            val lastSeen = if (serverUpdatedMs > 0L) serverUpdatedMs else rawLastSeen
            val batteryPct = doc.getLong("batteryPercent")?.toInt()?.takeIf { it in 0..100 } ?: -1
            val isCharging = doc.getBoolean("isCharging") ?: false
            val btBatteryPct = doc.getLong("bluetoothBatteryPercent")?.toInt()?.takeIf { it in 0..100 } ?: -1
            val btName = sanitizeBluetoothName(doc.getString("bluetoothName"))
            val rawCallStatus = doc.getString("callStatus")?.trim()?.lowercase().orEmpty()
            val callStatus = if (rawCallStatus == "sim" || rawCallStatus == "voip" || rawCallStatus == "idle") rawCallStatus else ""
            val callStatusSinceMs = if (callStatus == "sim" || callStatus == "voip") {
                (doc.getLong("callStatusSinceMs") ?: 0L).takeIf { it > 0L } ?: 0L
            } else {
                0L
            }
            val rawCamStatus = doc.getString("cameraStatus")?.trim()?.lowercase().orEmpty()
            val cameraStatus = if (rawCamStatus == "on" || rawCamStatus == "off") rawCamStatus else ""
            val cameraStatusSinceMs = if (cameraStatus == "on") {
                (doc.getLong("cameraStatusSinceMs") ?: 0L).takeIf { it > 0L } ?: 0L
            } else {
                0L
            }
            val rawScreenState = doc.getString("screenState")?.trim()?.lowercase().orEmpty()
            val screenState = if (rawScreenState == "on" || rawScreenState == "locked" || rawScreenState == "off") rawScreenState else ""
            val screenStateSinceMs = if (screenState.isNotEmpty()) {
                (doc.getLong("screenStateSinceMs") ?: 0L).takeIf { it > 0L } ?: 0L
            } else {
                0L
            }
            val rawNetMode = doc.getString("networkMode")?.trim()?.lowercase().orEmpty()
            val networkMode = if (rawNetMode == "wifi" || rawNetMode == "mobile" || rawNetMode == "other") rawNetMode else ""
            val networkName = sanitizeNetworkLabel(doc.getString("networkName"), 32)
            val networkType = sanitizeNetworkLabel(doc.getString("networkType"), 16)
            val networkBars = doc.getLong("networkBars")?.toInt()?.takeIf { it in 0..4 } ?: -1
            val networkDbm = doc.getLong("networkDbm")?.toInt()?.takeIf { it in -160..-1 } ?: 0
            val networkRoaming = doc.getBoolean("networkRoaming") ?: false
            val usageAccessGranted = doc.getBoolean("usageAccessGranted") ?: false
            val notifAccessGranted = doc.getBoolean("notifAccessGranted") ?: false
            val currentApp = sanitizeAppLabel(doc.getString("currentApp"))
            val runningApps = (doc.get("runningApps") as? List<*>)
                ?.mapNotNull { sanitizeAppLabel(it as? String).takeIf(String::isNotEmpty) }
                ?.distinctBy { it.lowercase() }
                ?.take(MAX_RUNNING_APPS)
                ?: emptyList()
            val appsUpdatedAtMs = doc.getLong("appsUpdatedAtMs") ?: 0L
            val refreshAppsAtMs = doc.getLong("refreshAppsAtMs") ?: 0L
            InstalledDeviceInfo(
                installId = id,
                uid = uid,
                email = email,
                displayName = name,
                deviceModel = model,
                androidVersion = os,
                appVersionName = verName,
                appVersionCode = verCode,
                lastSeenMs = lastSeen,
                batteryPercent = batteryPct,
                isCharging = isCharging,
                bluetoothBatteryPercent = btBatteryPct,
                bluetoothName = btName,
                callStatus = callStatus,
                callStatusSinceMs = callStatusSinceMs,
                cameraStatus = cameraStatus,
                cameraStatusSinceMs = cameraStatusSinceMs,
                screenState = screenState,
                screenStateSinceMs = screenStateSinceMs,
                networkMode = networkMode,
                networkName = networkName,
                networkType = networkType,
                networkBars = networkBars,
                networkDbm = networkDbm,
                networkRoaming = networkRoaming,
                usageAccessGranted = usageAccessGranted,
                notifAccessGranted = notifAccessGranted,
                currentApp = currentApp,
                runningApps = runningApps,
                appsUpdatedAtMs = appsUpdatedAtMs,
                refreshAppsAtMs = refreshAppsAtMs,
            )
        }
    }

    /**
     * Registers or refreshes this phone's install record in `/deviceInstalls/{installId}`.
     * Throttled to at most once every 2 minutes unless `force = true` or version/name/account changed.
     */
    fun registerDeviceIfNeeded(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        displayNameOverride: String = "",
        force: Boolean = false,
    ) {
        if (firestore == null || auth == null || auth.currentUser == null) return
        scope.launch {
            checkInNow(
                appContext = appContext,
                firestore = firestore,
                auth = auth,
                displayNameOverride = displayNameOverride,
                force = force,
            )
        }
    }

    fun startAdminListening(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
    ) {
        val user = auth?.currentUser
        if (firestore == null || auth == null || user == null) return
        if (adminListener != null && listeningUid == user.uid) return
        stopAdminListening()
        listeningUid = user.uid
        try {
            adminListener = firestore.collection(COLLECTION)
                .orderBy("lastSeenMs", Query.Direction.DESCENDING)
                .limit(MAX_ADMIN_LIST_LIMIT)
                .addSnapshotListener { snap, err ->
                    if (err != null) {
                        logFirestoreError(auth, err, FirestoreOperationType.LIST, COLLECTION)
                        return@addSnapshotListener
                    }
                    if (snap == null) return@addSnapshotListener
                    val list = parseDevices(snap)
                    _state.value = InstalledDevicesState(
                        loading = false,
                        devices = list,
                        error = null,
                        lastLoadedAtMs = ServerClock.nowMs(),
                    )
                }
        } catch (t: Throwable) {
            Log.w(TAG, "Admin device live listener skipped: ${t.message}")
        }
    }

    fun stopAdminListening() {
        try {
            adminListener?.remove()
        } catch (_: Throwable) {
        }
        adminListener = null
        listeningUid = null
    }

    /** Admin-only bounded one-time query to inspect all installed devices. */
    fun loadInstalledDevices(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
    ) {
        if (firestore == null || auth == null || auth.currentUser == null) {
            _state.value = _state.value.copy(loading = false, error = "Please sign in with Google first.")
            return
        }
        _state.value = _state.value.copy(loading = true, error = null)
        scope.launch {
            try {
                val query = firestore.collection(COLLECTION)
                    .orderBy("lastSeenMs", Query.Direction.DESCENDING)
                    .limit(MAX_ADMIN_LIST_LIMIT)
                val snap = try {
                    query.get(Source.SERVER).await()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    query.get().await()
                }
                val list = parseDevices(snap)
                _state.value = InstalledDevicesState(
                    loading = false,
                    devices = list,
                    error = null,
                    lastLoadedAtMs = ServerClock.nowMs(),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.LIST, COLLECTION)
                _state.value = _state.value.copy(
                    loading = false,
                    error = "Couldn't load devices: ${t.message?.take(90) ?: "error"}",
                )
            }
        }
    }

    /** Admin-only instant ping requesting the target device to push live running apps immediately. */
    fun requestLiveAppsRefresh(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        installId: String,
    ) {
        if (firestore == null || auth == null || auth.currentUser == null || installId.isBlank()) return
        scope.launch {
            try {
                val pingMs = ServerClock.nowMs()
                firestore.collection(COLLECTION).document(installId)
                    .update("refreshAppsAtMs", pingMs)
                    .await()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.UPDATE, "$COLLECTION/$installId")
            }
        }
    }

    /** Admin-only removal of an old/uninstalled device record. */
    fun removeDeviceRecord(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        installId: String,
    ) {
        if (firestore == null || auth == null || installId.isBlank()) return
        scope.launch {
            try {
                firestore.collection(COLLECTION).document(installId).delete().await()
                _state.value = _state.value.copy(
                    devices = _state.value.devices.filterNot { it.installId == installId },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.DELETE, "$COLLECTION/$installId")
            }
        }
    }

    /** Admin-only 1-tap cleanup of older duplicate records sharing the same (uid, deviceModel). */
    fun removeDuplicateDeviceRecords(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        onDone: (Int, String?) -> Unit = { _, _ -> },
    ) {
        if (firestore == null || auth == null) {
            onDone(0, "Sign in required.")
            return
        }
        val current = _state.value.devices
        if (current.size <= 1) {
            onDone(0, null)
            return
        }
        val keepIds = current
            .groupBy { "${it.uid.lowercase()}|${it.deviceModel.lowercase()}" }
            .values
            .mapNotNull { group -> group.maxByOrNull { it.lastSeenMs }?.installId }
            .toSet()
        val staleIds = current.map { it.installId }.filterNot { it in keepIds }
        if (staleIds.isEmpty()) {
            onDone(0, null)
            return
        }
        scope.launch {
            val removed = mutableSetOf<String>()
            var lastErr: String? = null
            for (id in staleIds) {
                try {
                    firestore.collection(COLLECTION).document(id).delete().await()
                    removed.add(id)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    lastErr = t.message?.take(80)
                    logFirestoreError(auth, t, FirestoreOperationType.DELETE, "$COLLECTION/$id")
                }
            }
            if (removed.isNotEmpty()) {
                _state.value = _state.value.copy(
                    devices = _state.value.devices.filterNot { it.installId in removed },
                )
            }
            withContext(Dispatchers.Main) {
                onDone(removed.size, if (removed.isEmpty()) lastErr else null)
            }
        }
    }

    private fun logFirestoreError(
        auth: FirebaseAuth,
        error: Throwable,
        operationType: FirestoreOperationType,
        path: String,
    ) {
        val user = auth.currentUser
        val providers = JSONArray()
        user?.providerData?.forEach { p ->
            providers.put(
                JSONObject().apply {
                    put("providerId", p.providerId)
                    put("email", p.email)
                },
            )
        }
        val errInfo = JSONObject().apply {
            put("error", error.message ?: error.toString())
            put("operationType", operationType.wire)
            put("path", path)
            put(
                "authInfo",
                JSONObject().apply {
                    put("userId", user?.uid)
                    put("email", user?.email)
                    put("emailVerified", user?.isEmailVerified)
                    put("isAnonymous", user?.isAnonymous)
                    put("providerInfo", providers)
                },
            )
        }
        Log.e(TAG, "Firestore Error: $errInfo")
    }

    fun close() {
        stopAdminListening()
        scope.cancel()
    }
}
