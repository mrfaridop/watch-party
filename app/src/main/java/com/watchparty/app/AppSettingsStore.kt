package com.watchparty.app

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.io.IOException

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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContext: Context? = null

    private val _savedName = MutableStateFlow("")
    val savedNameFlow: StateFlow<String> = _savedName.asStateFlow()

    private val _preferredQuality = MutableStateFlow(0)
    val preferredQualityFlow: StateFlow<Int> = _preferredQuality.asStateFlow()

    fun init(context: Context) {
        if (appContext != null) return
        synchronized(this) {
            if (appContext != null) return
            val app = context.applicationContext
            appContext = app
            scope.launch {
                app.watchPartyDataStore.data
                    .catch { err ->
                        if (err is IOException) emit(emptyPreferences()) else throw err
                    }
                    .collect { prefs ->
                        _savedName.value = prefs[KEY_NAME].orEmpty()
                        _preferredQuality.value = (prefs[KEY_PREFERRED_QUALITY] ?: 0).coerceAtLeast(0)
                    }
            }
        }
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
}
