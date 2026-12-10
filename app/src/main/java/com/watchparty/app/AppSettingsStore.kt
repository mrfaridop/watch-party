package com.watchparty.app

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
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
    private val KEY_INSTALL_ID = stringPreferencesKey("device_install_id")
    private val KEY_LAST_CHECKIN_MS = longPreferencesKey("device_last_checkin_ms")
    private val KEY_LAST_CHECKIN_SIG = stringPreferencesKey("device_last_checkin_sig")
    private val KEY_DISMISSED_BROADCAST_ID = stringPreferencesKey("dismissed_broadcast_id")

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

    private val _dismissedBroadcastId = MutableStateFlow("")
    val dismissedBroadcastIdFlow: StateFlow<String> = _dismissedBroadcastId.asStateFlow()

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
                            _dismissedBroadcastId.value = prefs[KEY_DISMISSED_BROADCAST_ID].orEmpty()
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
}
