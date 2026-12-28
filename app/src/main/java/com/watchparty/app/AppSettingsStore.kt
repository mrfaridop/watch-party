package com.watchparty.app

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID

private val Context.watchPartyDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "watchparty_settings",
    produceMigrations = { ctx ->
        // One-time automatic migration from legacy SharedPreferences("watchparty")
        listOf(SharedPreferencesMigration(ctx, "watchparty"))
    },
)

object AudioQualityPreset {
    const val AUTO = 0
    const val LOW = 1
    const val MEDIUM = 2
    const val HIGH = 3
    const val HIGHEST = 4

    fun coerce(value: Int): Int = value.coerceIn(AUTO, HIGHEST)

    fun label(preset: Int, isSpotify: Boolean): String = when (preset) {
        LOW -> "Low"
        MEDIUM -> "Normal"
        HIGH -> "High"
        HIGHEST -> if (isSpotify) "Highest (Very High)" else "Highest"
        else -> "Auto"
    }

    fun shortLabel(preset: Int): String = when (preset) {
        LOW -> "Low"
        MEDIUM -> "Normal"
        HIGH -> "High"
        HIGHEST -> "Highest"
        else -> "Auto"
    }
}

object CrossfadeMode {
    const val OFF = 0
    const val MANUAL = 1
    const val AUTOMATIC = 2
    const val DEFAULT_MANUAL_SECONDS = 6
    const val MAX_MANUAL_SECONDS = 15

    fun coerce(value: Int): Int = value.coerceIn(OFF, AUTOMATIC)

    fun clampSeconds(seconds: Int): Int = seconds.coerceIn(1, MAX_MANUAL_SECONDS)

    fun badgeLabel(mode: Int, manualSeconds: Int): String = when (coerce(mode)) {
        AUTOMATIC -> "Auto"
        MANUAL -> "${clampSeconds(manualSeconds)}s"
        else -> "Off"
    }

    /**
     * Computes the actual crossfade overlap duration in seconds for the active track.
     * Automatic mode skips very short clips (<35s) and long movies/podcasts (>12m),
     * while applying a smooth musical 3s-6s overlap for songs.
     */
    fun computeEffectiveSeconds(
        mode: Int,
        manualSeconds: Int,
        trackDurationSec: Double,
        isSpotifyTrack: Boolean,
    ): Double = when (coerce(mode)) {
        OFF -> 0.0
        MANUAL -> {
            val target = clampSeconds(manualSeconds).toDouble()
            if (trackDurationSec > 0.0) {
                if (trackDurationSec < 12.0) 0.0
                else target.coerceAtMost(trackDurationSec * 0.35).coerceAtLeast(1.0)
            } else {
                target
            }
        }
        AUTOMATIC -> {
            if (trackDurationSec <= 0.0) {
                if (isSpotifyTrack) 5.0 else 4.0
            } else if (trackDurationSec < 35.0 || trackDurationSec > 720.0) {
                0.0
            } else if (isSpotifyTrack) {
                when {
                    trackDurationSec >= 210.0 -> 6.0
                    trackDurationSec >= 140.0 -> 5.0
                    else -> 4.0
                }
            } else {
                when {
                    trackDurationSec >= 200.0 -> 5.0
                    trackDurationSec >= 120.0 -> 4.0
                    else -> 3.0
                }
            }
        }
        else -> 0.0
    }
}

object DjMixStyle {
    const val SMOOTH = 0
    const val BASS_SWAP = 1
    const val FILTER_SWEEP = 2
    const val ECHO_CUT = 3
    const val SLOWED_REVERB = 4

    val ALL = listOf(BASS_SWAP, FILTER_SWEEP, ECHO_CUT, SLOWED_REVERB, SMOOTH)

    fun coerce(value: Int): Int = value.coerceIn(SMOOTH, SLOWED_REVERB)

    fun label(style: Int): String = when (coerce(style)) {
        BASS_SWAP -> "Bass Swap"
        FILTER_SWEEP -> "Filter Sweep"
        ECHO_CUT -> "Echo Cut"
        SLOWED_REVERB -> "Slowed+Reverb"
        else -> "Smooth Fade"
    }

    fun shortLabel(style: Int): String = when (coerce(style)) {
        BASS_SWAP -> "Bass Swap"
        FILTER_SWEEP -> "Filter"
        ECHO_CUT -> "Echo Cut"
        SLOWED_REVERB -> "Reverb"
        else -> "Smooth"
    }

    fun description(style: Int): String = when (coerce(style)) {
        BASS_SWAP -> "Cuts outgoing bass before swapping in the new track's kick — zero drum clash."
        FILTER_SWEEP -> "Sweeps the ending song thin with a high-pass filter while opening the next track cleanly."
        ECHO_CUT -> "Adds a rhythmic echo tail on the ending song with a crisp DJ transition cut."
        SLOWED_REVERB -> "Blends with warm low-end boost and soft ambient reverb tail."
        else -> "Classic equal-power volume crossfade with flat EQ."
    }
}

/**
 * Modern Jetpack DataStore-backed local preferences store.
 * Reads stay non-blocking via hot StateFlows (zero main-thread disk I/O),
 * and writes commit atomically on Dispatchers.IO.
 */
object AppSettingsStore {

    private val KEY_NAME = stringPreferencesKey("name")
    private val KEY_PREFERRED_QUALITY = intPreferencesKey("preferred_quality")
    private val KEY_PREFERRED_YT_AUDIO_QUALITY = intPreferencesKey("preferred_yt_audio_quality")
    private val KEY_PREFERRED_SPOTIFY_AUDIO_QUALITY = intPreferencesKey("preferred_spotify_audio_quality")
    private val KEY_VOICE_BOOST_ENABLED = booleanPreferencesKey("voice_boost_enabled")
    private val KEY_VOICE_GAIN = floatPreferencesKey("voice_gain_multiplier")
    private val KEY_AUTO_DUCK_ENABLED = booleanPreferencesKey("voice_auto_duck_enabled")
    private val KEY_VOLUME_NORMALIZATION_ENABLED = booleanPreferencesKey("volume_normalization_enabled")
    private val KEY_BLUETOOTH_MIC_ENABLED = booleanPreferencesKey("voice_auto_bluetooth_mic_enabled")
    private val KEY_VOICE_AINS_ENABLED = booleanPreferencesKey("voice_ains_enabled")
    private val KEY_VOICE_RAW_MIC_ENABLED = booleanPreferencesKey("voice_raw_mic_enabled")
    private val KEY_VOICE_CHATROOM_SCENARIO = booleanPreferencesKey("voice_chatroom_scenario")
    private val KEY_VOICE_MIC_GAIN_PERCENT = intPreferencesKey("voice_mic_gain_percent")
    private val KEY_VOICE_AEC_ENABLED = booleanPreferencesKey("voice_aec_enabled")
    private val KEY_VOICE_AGC_ENABLED = booleanPreferencesKey("voice_agc_enabled")
    private val KEY_CROSSFADE_MODE = intPreferencesKey("crossfade_mode")
    private val KEY_CROSSFADE_SECONDS = intPreferencesKey("crossfade_seconds")
    private val KEY_DJ_MIX_STYLE = intPreferencesKey("dj_mix_style")
    private val KEY_DJ_BEATMATCH_ENABLED = booleanPreferencesKey("dj_beatmatch_enabled")
    private val KEY_DJ_SMART_SKIP_ENABLED = booleanPreferencesKey("dj_smart_skip_enabled")
    private val KEY_DJ_BRAKE_ENABLED = booleanPreferencesKey("dj_brake_enabled")
    private val KEY_INSTALL_ID = stringPreferencesKey("device_install_id")
    private val KEY_LAST_CHECKIN_MS = longPreferencesKey("device_last_checkin_ms")
    private val KEY_LAST_CHECKIN_SIG = stringPreferencesKey("device_last_checkin_sig")
    private val KEY_DISMISSED_BROADCAST_ID = stringPreferencesKey("dismissed_broadcast_id")
    private val KEY_THEME_MODE = intPreferencesKey("theme_mode")
    private val KEY_CHAT_WALLPAPER_ID = intPreferencesKey("chat_wallpaper_id")
    private val KEY_APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
    private val KEY_APP_LOCK_TIMEOUT_SEC = intPreferencesKey("app_lock_timeout_sec")
    private val KEY_READ_RECEIPTS_ENABLED = booleanPreferencesKey("read_receipts_enabled")
    private val KEY_TYPING_INDICATORS_ENABLED = booleanPreferencesKey("typing_indicators_enabled")
    private val KEY_SHARE_CALL_STATUS_ENABLED = booleanPreferencesKey("share_call_status_enabled")
    private val KEY_INVITE_RINGTONE_ENABLED = booleanPreferencesKey("invite_ringtone_enabled")
    private val KEY_FCM_TOKEN = stringPreferencesKey("fcm_token")
    private val KEY_APP_LANGUAGE = stringPreferencesKey("app_language")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContext: Context? = null

    private val _savedName = MutableStateFlow("")
    val savedNameFlow: StateFlow<String> = _savedName.asStateFlow()

    private val _preferredQuality = MutableStateFlow(0)
    val preferredQualityFlow: StateFlow<Int> = _preferredQuality.asStateFlow()

    private val _preferredYoutubeAudioQuality = MutableStateFlow(AudioQualityPreset.AUTO)
    val preferredYoutubeAudioQualityFlow: StateFlow<Int> = _preferredYoutubeAudioQuality.asStateFlow()

    private val _preferredSpotifyAudioQuality = MutableStateFlow(AudioQualityPreset.AUTO)
    val preferredSpotifyAudioQualityFlow: StateFlow<Int> = _preferredSpotifyAudioQuality.asStateFlow()

    private val _voiceBoostEnabled = MutableStateFlow(true)
    val voiceBoostEnabledFlow: StateFlow<Boolean> = _voiceBoostEnabled.asStateFlow()

    private val _voiceGain = MutableStateFlow(1.35f)
    val voiceGainFlow: StateFlow<Float> = _voiceGain.asStateFlow()

    private val _autoDuckEnabled = MutableStateFlow(true)
    val autoDuckEnabledFlow: StateFlow<Boolean> = _autoDuckEnabled.asStateFlow()

    private val _volumeNormalizationEnabled = MutableStateFlow(false)
    val volumeNormalizationEnabledFlow: StateFlow<Boolean> = _volumeNormalizationEnabled.asStateFlow()

    private val _bluetoothMicEnabled = MutableStateFlow(true)
    val bluetoothMicEnabledFlow: StateFlow<Boolean> = _bluetoothMicEnabled.asStateFlow()

    private val _voiceAinsEnabled = MutableStateFlow(false)
    val voiceAinsEnabledFlow: StateFlow<Boolean> = _voiceAinsEnabled.asStateFlow()

    private val _voiceRawMicEnabled = MutableStateFlow(false)
    val voiceRawMicEnabledFlow: StateFlow<Boolean> = _voiceRawMicEnabled.asStateFlow()

    private val _voiceChatroomScenario = MutableStateFlow(false)
    val voiceChatroomScenarioFlow: StateFlow<Boolean> = _voiceChatroomScenario.asStateFlow()

    private val _voiceMicGainPercent = MutableStateFlow(100)
    val voiceMicGainPercentFlow: StateFlow<Int> = _voiceMicGainPercent.asStateFlow()

    private val _voiceAecEnabled = MutableStateFlow(true)
    val voiceAecEnabledFlow: StateFlow<Boolean> = _voiceAecEnabled.asStateFlow()

    private val _voiceAgcEnabled = MutableStateFlow(true)
    val voiceAgcEnabledFlow: StateFlow<Boolean> = _voiceAgcEnabled.asStateFlow()

    private val _crossfadeMode = MutableStateFlow(CrossfadeMode.AUTOMATIC)
    val crossfadeModeFlow: StateFlow<Int> = _crossfadeMode.asStateFlow()

    private val _crossfadeSeconds = MutableStateFlow(6)
    val crossfadeSecondsFlow: StateFlow<Int> = _crossfadeSeconds.asStateFlow()

    private val _djMixStyle = MutableStateFlow(DjMixStyle.BASS_SWAP)
    val djMixStyleFlow: StateFlow<Int> = _djMixStyle.asStateFlow()

    private val _djBeatmatchEnabled = MutableStateFlow(false)
    val djBeatmatchEnabledFlow: StateFlow<Boolean> = _djBeatmatchEnabled.asStateFlow()

    private val _djSmartSkipEnabled = MutableStateFlow(true)
    val djSmartSkipEnabledFlow: StateFlow<Boolean> = _djSmartSkipEnabled.asStateFlow()

    private val _djBrakeEnabled = MutableStateFlow(false)
    val djBrakeEnabledFlow: StateFlow<Boolean> = _djBrakeEnabled.asStateFlow()

    private val _dismissedBroadcastId = MutableStateFlow("")
    val dismissedBroadcastIdFlow: StateFlow<String> = _dismissedBroadcastId.asStateFlow()

    private val _themeMode = MutableStateFlow(ThemeMode.DARK)
    val themeModeFlow: StateFlow<Int> = _themeMode.asStateFlow()

    private val _chatWallpaperId = MutableStateFlow(0)
    val chatWallpaperIdFlow: StateFlow<Int> = _chatWallpaperId.asStateFlow()

    private val _appLockEnabled = MutableStateFlow(false)
    val appLockEnabledFlow: StateFlow<Boolean> = _appLockEnabled.asStateFlow()

    private val _appLockTimeoutSec = MutableStateFlow(60)
    val appLockTimeoutSecFlow: StateFlow<Int> = _appLockTimeoutSec.asStateFlow()

    private val _readReceiptsEnabled = MutableStateFlow(true)
    val readReceiptsEnabledFlow: StateFlow<Boolean> = _readReceiptsEnabled.asStateFlow()

    private val _typingIndicatorsEnabled = MutableStateFlow(true)
    val typingIndicatorsEnabledFlow: StateFlow<Boolean> = _typingIndicatorsEnabled.asStateFlow()

    private val _shareCallStatusEnabled = MutableStateFlow(true)
    val shareCallStatusEnabledFlow: StateFlow<Boolean> = _shareCallStatusEnabled.asStateFlow()

    private val _inviteRingtoneEnabled = MutableStateFlow(true)
    val inviteRingtoneEnabledFlow: StateFlow<Boolean> = _inviteRingtoneEnabled.asStateFlow()

    private val _fcmToken = MutableStateFlow("")
    val fcmTokenFlow: StateFlow<String> = _fcmToken.asStateFlow()

    private val _appLanguage = MutableStateFlow("")
    val appLanguageFlow: StateFlow<String> = _appLanguage.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loadedFlow: StateFlow<Boolean> = _loaded.asStateFlow()

    private val initialLoaded = CompletableDeferred<Unit>()

    fun init(context: Context) {
        if (appContext != null) return
        synchronized(this) {
            if (appContext != null) return
            val app = context.applicationContext
            appContext = app
            scope.launch {
                try {
                    app.watchPartyDataStore.data
                        .catch { err ->
                            if (err is IOException) emit(emptyPreferences()) else throw err
                        }
                        .collect { prefs ->
                            _savedName.value = prefs[KEY_NAME].orEmpty()
                            _preferredQuality.value = (prefs[KEY_PREFERRED_QUALITY] ?: 0).coerceAtLeast(0)
                            _preferredYoutubeAudioQuality.value = AudioQualityPreset.coerce(
                                prefs[KEY_PREFERRED_YT_AUDIO_QUALITY] ?: AudioQualityPreset.AUTO,
                            )
                            _preferredSpotifyAudioQuality.value = AudioQualityPreset.coerce(
                                prefs[KEY_PREFERRED_SPOTIFY_AUDIO_QUALITY] ?: AudioQualityPreset.AUTO,
                            )
                            _voiceBoostEnabled.value = prefs[KEY_VOICE_BOOST_ENABLED] ?: true
                            _voiceGain.value = (prefs[KEY_VOICE_GAIN] ?: 1.35f).coerceIn(0.2f, 2.0f)
                            _autoDuckEnabled.value = prefs[KEY_AUTO_DUCK_ENABLED] ?: true
                            _volumeNormalizationEnabled.value = prefs[KEY_VOLUME_NORMALIZATION_ENABLED] ?: false
                            _bluetoothMicEnabled.value = prefs[KEY_BLUETOOTH_MIC_ENABLED] ?: true
                            _voiceAinsEnabled.value = prefs[KEY_VOICE_AINS_ENABLED] ?: false
                            _voiceRawMicEnabled.value = prefs[KEY_VOICE_RAW_MIC_ENABLED] ?: false
                            _voiceChatroomScenario.value = prefs[KEY_VOICE_CHATROOM_SCENARIO] ?: false
                            _voiceMicGainPercent.value = (prefs[KEY_VOICE_MIC_GAIN_PERCENT] ?: 100).coerceIn(50, 200)
                            _voiceAecEnabled.value = prefs[KEY_VOICE_AEC_ENABLED] ?: true
                            _voiceAgcEnabled.value = prefs[KEY_VOICE_AGC_ENABLED] ?: true
                            _crossfadeMode.value = CrossfadeMode.coerce(
                                prefs[KEY_CROSSFADE_MODE] ?: CrossfadeMode.AUTOMATIC,
                            )
                            _crossfadeSeconds.value = CrossfadeMode.clampSeconds(
                                prefs[KEY_CROSSFADE_SECONDS] ?: 6,
                            )
                            _djMixStyle.value = DjMixStyle.coerce(
                                prefs[KEY_DJ_MIX_STYLE] ?: DjMixStyle.BASS_SWAP,
                            )
                            _djBeatmatchEnabled.value = prefs[KEY_DJ_BEATMATCH_ENABLED] ?: false
                            _djSmartSkipEnabled.value = prefs[KEY_DJ_SMART_SKIP_ENABLED] ?: true
                            _djBrakeEnabled.value = prefs[KEY_DJ_BRAKE_ENABLED] ?: false
                            _dismissedBroadcastId.value = prefs[KEY_DISMISSED_BROADCAST_ID].orEmpty()
                            _themeMode.value = ThemeMode.coerce(prefs[KEY_THEME_MODE] ?: ThemeMode.DARK)
                            _chatWallpaperId.value = (prefs[KEY_CHAT_WALLPAPER_ID] ?: 0).coerceIn(0, 5)
                            _appLockEnabled.value = prefs[KEY_APP_LOCK_ENABLED] ?: false
                            _appLockTimeoutSec.value = (prefs[KEY_APP_LOCK_TIMEOUT_SEC] ?: 60).coerceIn(0, 300)
                            _readReceiptsEnabled.value = prefs[KEY_READ_RECEIPTS_ENABLED] ?: true
                            _typingIndicatorsEnabled.value = prefs[KEY_TYPING_INDICATORS_ENABLED] ?: true
                            _shareCallStatusEnabled.value = prefs[KEY_SHARE_CALL_STATUS_ENABLED] ?: true
                            _inviteRingtoneEnabled.value = prefs[KEY_INVITE_RINGTONE_ENABLED] ?: true
                            _fcmToken.value = prefs[KEY_FCM_TOKEN].orEmpty()
                            _appLanguage.value = prefs[KEY_APP_LANGUAGE].orEmpty()
                            if (!initialLoaded.isCompleted) initialLoaded.complete(Unit)
                            _loaded.value = true
                        }
                } finally {
                    if (!initialLoaded.isCompleted) initialLoaded.complete(Unit)
                    _loaded.value = true
                }
            }
        }
    }

    suspend fun awaitLoaded() {
        initialLoaded.await()
    }

    fun getSavedName(context: Context): String {
        init(context)
        return _savedName.value
    }

    fun setSavedName(context: Context, value: String) {
        init(context)
        _savedName.value = value
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_NAME] = value
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getPreferredQuality(context: Context): Int {
        init(context)
        return _preferredQuality.value
    }

    fun setPreferredQuality(context: Context, height: Int) {
        init(context)
        val clamped = height.coerceAtLeast(0)
        _preferredQuality.value = clamped
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_PREFERRED_QUALITY] = clamped
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getPreferredAudioQuality(context: Context, isSpotify: Boolean): Int {
        init(context)
        return if (isSpotify) _preferredSpotifyAudioQuality.value else _preferredYoutubeAudioQuality.value
    }

    fun setPreferredAudioQuality(context: Context, isSpotify: Boolean, preset: Int) {
        init(context)
        val clamped = AudioQualityPreset.coerce(preset)
        if (isSpotify) {
            _preferredSpotifyAudioQuality.value = clamped
        } else {
            _preferredYoutubeAudioQuality.value = clamped
        }
        val key = if (isSpotify) KEY_PREFERRED_SPOTIFY_AUDIO_QUALITY else KEY_PREFERRED_YT_AUDIO_QUALITY
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[key] = clamped
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getVoiceBoostEnabled(context: Context): Boolean {
        init(context)
        return _voiceBoostEnabled.value
    }

    fun setVoiceBoostEnabled(context: Context, enabled: Boolean) {
        init(context)
        _voiceBoostEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_VOICE_BOOST_ENABLED] = enabled
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getVoiceGain(context: Context): Float {
        init(context)
        return _voiceGain.value
    }

    fun setVoiceGain(context: Context, gain: Float) {
        init(context)
        val clamped = gain.coerceIn(0.2f, 2.0f)
        _voiceGain.value = clamped
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_VOICE_GAIN] = clamped
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getAutoDuckEnabled(context: Context): Boolean {
        init(context)
        return _autoDuckEnabled.value
    }

    fun setAutoDuckEnabled(context: Context, enabled: Boolean) {
        init(context)
        _autoDuckEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_AUTO_DUCK_ENABLED] = enabled
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getVolumeNormalizationEnabled(context: Context): Boolean {
        init(context)
        return _volumeNormalizationEnabled.value
    }

    fun setVolumeNormalizationEnabled(context: Context, enabled: Boolean) {
        init(context)
        _volumeNormalizationEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_VOLUME_NORMALIZATION_ENABLED] = enabled
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getBluetoothMicEnabled(context: Context): Boolean {
        init(context)
        return _bluetoothMicEnabled.value
    }

    fun setBluetoothMicEnabled(context: Context, enabled: Boolean) {
        init(context)
        _bluetoothMicEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_BLUETOOTH_MIC_ENABLED] = enabled
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getVoiceAinsEnabled(context: Context): Boolean {
        init(context)
        return _voiceAinsEnabled.value
    }

    fun setVoiceAinsEnabled(context: Context, enabled: Boolean) {
        init(context)
        _voiceAinsEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_VOICE_AINS_ENABLED] = enabled }
            } catch (_: Throwable) {
            }
        }
    }

    fun getVoiceRawMicEnabled(context: Context): Boolean {
        init(context)
        return _voiceRawMicEnabled.value
    }

    fun setVoiceRawMicEnabled(context: Context, enabled: Boolean) {
        init(context)
        _voiceRawMicEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_VOICE_RAW_MIC_ENABLED] = enabled }
            } catch (_: Throwable) {
            }
        }
    }

    fun getVoiceChatroomScenario(context: Context): Boolean {
        init(context)
        return _voiceChatroomScenario.value
    }

    fun setVoiceChatroomScenario(context: Context, enabled: Boolean) {
        init(context)
        _voiceChatroomScenario.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_VOICE_CHATROOM_SCENARIO] = enabled }
            } catch (_: Throwable) {
            }
        }
    }

    fun getVoiceMicGainPercent(context: Context): Int {
        init(context)
        return _voiceMicGainPercent.value
    }

    fun setVoiceMicGainPercent(context: Context, percent: Int) {
        init(context)
        val clamped = percent.coerceIn(50, 200)
        _voiceMicGainPercent.value = clamped
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_VOICE_MIC_GAIN_PERCENT] = clamped }
            } catch (_: Throwable) {
            }
        }
    }

    fun getVoiceAecEnabled(context: Context): Boolean {
        init(context)
        return _voiceAecEnabled.value
    }

    fun setVoiceAecEnabled(context: Context, enabled: Boolean) {
        init(context)
        _voiceAecEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_VOICE_AEC_ENABLED] = enabled }
            } catch (_: Throwable) {
            }
        }
    }

    fun getVoiceAgcEnabled(context: Context): Boolean {
        init(context)
        return _voiceAgcEnabled.value
    }

    fun setVoiceAgcEnabled(context: Context, enabled: Boolean) {
        init(context)
        _voiceAgcEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_VOICE_AGC_ENABLED] = enabled }
            } catch (_: Throwable) {
            }
        }
    }

    fun getCrossfadeMode(context: Context): Int {
        init(context)
        return _crossfadeMode.value
    }

    fun setCrossfadeMode(context: Context, mode: Int) {
        init(context)
        val clamped = CrossfadeMode.coerce(mode)
        _crossfadeMode.value = clamped
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_CROSSFADE_MODE] = clamped
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getCrossfadeSeconds(context: Context): Int {
        init(context)
        return _crossfadeSeconds.value
    }

    fun setCrossfadeSeconds(context: Context, seconds: Int) {
        init(context)
        val clamped = CrossfadeMode.clampSeconds(seconds)
        _crossfadeSeconds.value = clamped
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_CROSSFADE_SECONDS] = clamped
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getDjMixStyle(context: Context): Int {
        init(context)
        return _djMixStyle.value
    }

    fun setDjMixStyle(context: Context, style: Int) {
        init(context)
        val clamped = DjMixStyle.coerce(style)
        _djMixStyle.value = clamped
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_DJ_MIX_STYLE] = clamped
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getDjBeatmatchEnabled(context: Context): Boolean {
        init(context)
        return _djBeatmatchEnabled.value
    }

    fun setDjBeatmatchEnabled(context: Context, enabled: Boolean) {
        init(context)
        _djBeatmatchEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_DJ_BEATMATCH_ENABLED] = enabled
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getDjSmartSkipEnabled(context: Context): Boolean {
        init(context)
        return _djSmartSkipEnabled.value
    }

    fun setDjSmartSkipEnabled(context: Context, enabled: Boolean) {
        init(context)
        _djSmartSkipEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_DJ_SMART_SKIP_ENABLED] = enabled
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun getDjBrakeEnabled(context: Context): Boolean {
        init(context)
        return _djBrakeEnabled.value
    }

    fun setDjBrakeEnabled(context: Context, enabled: Boolean) {
        init(context)
        _djBrakeEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_DJ_BRAKE_ENABLED] = enabled
                }
            } catch (_: Throwable) {
            }
        }
    }

    /** Returns a stable per-install device ID persisted in Jetpack DataStore. */
    suspend fun getOrCreateInstallId(context: Context): String {
        init(context)
        val app = appContext ?: context.applicationContext
        var resolved = ""
        try {
            app.watchPartyDataStore.edit { prefs ->
                val existing = prefs[KEY_INSTALL_ID]?.trim().orEmpty()
                if (existing.length >= 8) {
                    resolved = existing
                } else {
                    val fresh = UUID.randomUUID().toString().replace("-", "").take(16)
                    prefs[KEY_INSTALL_ID] = fresh
                    resolved = fresh
                }
            }
        } catch (_: Throwable) {
        }
        return resolved.ifBlank { UUID.randomUUID().toString().replace("-", "").take(16) }
    }

    suspend fun getLastCheckin(context: Context): Pair<Long, String> {
        init(context)
        val app = appContext ?: context.applicationContext
        return try {
            val prefs = app.watchPartyDataStore.data
                .catch { err -> if (err is IOException) emit(emptyPreferences()) else throw err }
                .first()
            (prefs[KEY_LAST_CHECKIN_MS] ?: 0L) to prefs[KEY_LAST_CHECKIN_SIG].orEmpty()
        } catch (_: Throwable) {
            0L to ""
        }
    }

    suspend fun recordCheckin(context: Context, nowMs: Long, signature: String) {
        init(context)
        val app = appContext ?: context.applicationContext
        try {
            app.watchPartyDataStore.edit { prefs ->
                prefs[KEY_LAST_CHECKIN_MS] = nowMs
                prefs[KEY_LAST_CHECKIN_SIG] = signature
            }
        } catch (_: Throwable) {
        }
    }

    fun setDismissedBroadcastId(context: Context, broadcastId: String) {
        init(context)
        _dismissedBroadcastId.value = broadcastId
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs ->
                    prefs[KEY_DISMISSED_BROADCAST_ID] = broadcastId
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun setThemeMode(context: Context, mode: Int) {
        init(context)
        val clamped = ThemeMode.coerce(mode)
        _themeMode.value = clamped
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_THEME_MODE] = clamped }
            } catch (_: Throwable) {
            }
        }
    }

    fun setChatWallpaperId(context: Context, wallpaperId: Int) {
        init(context)
        val clamped = wallpaperId.coerceIn(0, 5)
        _chatWallpaperId.value = clamped
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_CHAT_WALLPAPER_ID] = clamped }
            } catch (_: Throwable) {
            }
        }
    }

    fun setAppLockEnabled(context: Context, enabled: Boolean) {
        init(context)
        _appLockEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_APP_LOCK_ENABLED] = enabled }
            } catch (_: Throwable) {
            }
        }
    }

    fun setAppLockTimeoutSec(context: Context, seconds: Int) {
        init(context)
        val clamped = seconds.coerceIn(0, 300)
        _appLockTimeoutSec.value = clamped
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_APP_LOCK_TIMEOUT_SEC] = clamped }
            } catch (_: Throwable) {
            }
        }
    }

    fun setReadReceiptsEnabled(context: Context, enabled: Boolean) {
        init(context)
        _readReceiptsEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_READ_RECEIPTS_ENABLED] = enabled }
            } catch (_: Throwable) {
            }
        }
    }

    fun setTypingIndicatorsEnabled(context: Context, enabled: Boolean) {
        init(context)
        _typingIndicatorsEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_TYPING_INDICATORS_ENABLED] = enabled }
            } catch (_: Throwable) {
            }
        }
    }

    fun setShareCallStatusEnabled(context: Context, enabled: Boolean) {
        init(context)
        _shareCallStatusEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_SHARE_CALL_STATUS_ENABLED] = enabled }
            } catch (_: Throwable) {
            }
        }
    }

    fun setInviteRingtoneEnabled(context: Context, enabled: Boolean) {
        init(context)
        _inviteRingtoneEnabled.value = enabled
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_INVITE_RINGTONE_ENABLED] = enabled }
            } catch (_: Throwable) {
            }
        }
    }

    fun setFcmToken(context: Context, token: String) {
        init(context)
        _fcmToken.value = token
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_FCM_TOKEN] = token }
            } catch (_: Throwable) {
            }
        }
    }

    fun setAppLanguage(context: Context, tag: String) {
        init(context)
        val clean = tag.trim().lowercase()
        _appLanguage.value = clean
        val app = appContext ?: context.applicationContext
        scope.launch {
            try {
                app.watchPartyDataStore.edit { prefs -> prefs[KEY_APP_LANGUAGE] = clean }
            } catch (_: Throwable) {
            }
        }
    }
}
