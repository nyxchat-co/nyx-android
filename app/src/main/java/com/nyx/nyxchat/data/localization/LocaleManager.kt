package com.nyx.nyxchat.data.localization

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages app localization and language changes
 */
@Singleton
class LocaleManager @Inject constructor(
    private val context: Context,
) : LocaleManagerInterface {

    /**
     * Sets the application locale
     */
    override fun setAppLocale(languageCode: String) {
        // Use AppCompatDelegate for all Android versions - it handles backwards compatibility
        val localeList = LocaleListCompat.forLanguageTags(languageCode)
        AppCompatDelegate.setApplicationLocales(localeList)
    }
}
