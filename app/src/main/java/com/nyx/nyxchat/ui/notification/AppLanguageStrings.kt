package com.nyx.nyxchat.ui.notification

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import com.nyx.nyxchat.ui.platform.inAppScript
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject

/**
 * Strings in the language the user picked in Nyx, for what is shown outside an activity: the
 * notifications, the names of their channels and the names of shared files.
 *
 * The language picker goes through `AppCompatDelegate.setApplicationLocales`. Below API 33 that
 * localises AppCompat activities only, so the Application's own resources stay in the system
 * language; on API 33 and above they follow, but only some time after a change. So every call
 * builds its context from [AppCompatDelegate.getApplicationLocales], on every API level, and a
 * change is picked up at once. With no language picked, the Application context already speaks the
 * right one. Safe from any thread.
 */
open class AppLanguageStrings
@Inject
constructor(
    @ApplicationContext private val context: Context,
) {
    open fun getString(@StringRes id: Int): String = localizedContext().getString(id)

    /** The string [id] with [args] filled into its placeholders. */
    open fun getString(@StringRes id: Int, vararg args: Any): String = localizedContext().getString(id, *args)

    /** The plural [id] for [quantity], with [quantity] as its one argument. */
    open fun getQuantityString(@PluralsRes id: Int, quantity: Int): String = localizedContext().resources.getQuantityString(id, quantity, quantity)

    /** The language of those strings, for the dates written beside them. */
    open fun locale(): Locale = localizedContext().resources.configuration.locales[0].inAppScript()

    private fun localizedContext(): Context {
        val locales = AppCompatDelegate.getApplicationLocales()
        if (locales.isEmpty) return context
        val configuration = Configuration(context.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags(locales.toLanguageTags()))
        }
        return context.createConfigurationContext(configuration)
    }
}
