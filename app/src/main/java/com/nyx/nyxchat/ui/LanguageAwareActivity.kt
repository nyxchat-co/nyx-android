package com.nyx.nyxchat.ui

import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.view.ContextThemeWrapper
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate

/**
 * An activity that handles `locale|layoutDirection` itself, so another language shows in place, as another theme does.
 *
 * From API 33 the system changes the app's language and tells the views. Below it AppCompat does, and tells the activity alone: what is
 * on screen would keep the old language until the next start.
 */
abstract class LanguageAwareActivity : AppCompatActivity() {

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val configuration = resources.configuration

        // The language is set on the activity's context as it is created, and a change of the system's language can put that one back.
        // Only the first is compared: the system may order the rest its own way
        val picked = AppCompatDelegate.getApplicationLocales()[0]
        val shown = configuration.locales[0]
        if (picked != null && (shown.language != picked.language || picked.script.isNotEmpty() && shown.script != picked.script)) {
            recreate()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
        window.decorView.layoutDirection = configuration.layoutDirection
        window.decorView.dispatchConfigurationChanged(configuration)
    }
}

/**
 * Shows an activity that is not AppCompat's in the language picked in the app, which below API 33 only AppCompat's own get. Called in
 * `attachBaseContext`, before anything reads the resources.
 */
fun ContextThemeWrapper.applyPickedLanguage() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
    val picked = AppCompatDelegate.getApplicationLocales()
    if (picked.isEmpty) return
    applyOverrideConfiguration(
        Configuration().apply {
            // A new Configuration carries a font scale of 1, which would override the person's
            fontScale = 0f
            setLocales(LocaleList.forLanguageTags(picked.toLanguageTags()))
        },
    )
}
