package com.watchparty.app

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.Preferences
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

/**
 * Modern Jetpack DataStore-backed local preferences store.
 * Reads stay non-blocking via hot StateFlows (zero main-thread disk I/O),
 * and writes commit atomically on Dispatchers.IO.
 */
object AppSettingsStore {

    private val KEY_NAME = stringPreferencesKey("name")
    private val KEY_PREFERRED_QUALITY = intPreferencesKey("preferred_quality")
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
