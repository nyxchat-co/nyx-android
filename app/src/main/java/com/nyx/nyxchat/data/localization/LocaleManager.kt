package com.nyx.nyxchat.data.localization

import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.nyx.nyxchat.ui.platform.inAppScript
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import android.app.LocaleManager as SystemLocaleManager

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
        // The stored code is the language alone: Serbian is asked for in Latin
        val localeList = LocaleListCompat.create(Locale.forLanguageTag(languageCode).inAppScript())
        AppCompatDelegate.setApplicationLocales(localeList)
    }

    /**
     * From API 33 the system keeps the app's language, and AppCompat reaches it only through an activity, so
     * [setAppLocale] does nothing at process start. This moves a Serbian kept in another script to Latin.
     */
    fun moveSerbianToLatin() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val system = context.getSystemService(SystemLocaleManager::class.java)
        val kept = system.applicationLocales
        if (kept.isEmpty) return
        val inScript = kept[0].inAppScript()
        if (inScript != kept[0]) system.applicationLocales = LocaleList(inScript)
    }
}
