package com.watchparty.app.core.i18n

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Lightweight per-app locale helper supporting System, English, and Hindi without AppCompat overhead.
 */
object LocaleHelper {
    const val SYSTEM = ""
    const val ENGLISH = "en"
    const val HINDI = "hi"

    fun normalize(tag: String?): String = when (tag?.trim()?.lowercase(Locale.ROOT)) {
        ENGLISH -> ENGLISH
        HINDI -> HINDI
        else -> SYSTEM
    }

    fun label(tag: String): String = when (normalize(tag)) {
        ENGLISH -> "English"
        HINDI -> "हिन्दी"
        else -> "System"
    }

    fun wrapContext(base: Context, languageTag: String): Context {
        val code = normalize(languageTag)
        if (code.isBlank() || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return base
        }
        return try {
            val locale = Locale.forLanguageTag(code)
            val cfg = Configuration(base.resources.configuration)
            cfg.setLocale(locale)
            cfg.setLocales(LocaleList(locale))
            base.createConfigurationContext(cfg)
        } catch (_: Throwable) {
            base
        }
    }

    private const val PREF_NAME = "wp_locale_mirror"
    private const val PREF_KEY = "lang_tag"

    fun readMirror(context: Context): String = try {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getString(PREF_KEY, "").orEmpty()
    } catch (_: Throwable) {
        ""
    }

    fun applyAppLocale(context: Context, languageTag: String) {
        val code = normalize(languageTag)
        try {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit().putString(PREF_KEY, code).apply()
        } catch (_: Throwable) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                val lm = context.getSystemService(LocaleManager::class.java) ?: return
                lm.applicationLocales = if (code.isBlank()) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(code)
                }
            } catch (_: Throwable) {
            }
        }
    }
}
