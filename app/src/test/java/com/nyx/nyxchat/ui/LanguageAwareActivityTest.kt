package com.nyx.nyxchat.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class LanguageAwareActivityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After
    fun tearDown() = AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())

    @Test
    fun `should show a picked language in place, with its direction`() {
        // Given
        shadowOf(context.packageManager).addOrUpdateActivity(
            ActivityInfo().apply {
                packageName = context.packageName
                name = ProbeActivity::class.java.name
                configChanges = ActivityInfo.CONFIG_LOCALE or ActivityInfo.CONFIG_LAYOUT_DIRECTION
            },
        )
        assertEquals(
            ActivityInfo.CONFIG_LOCALE or ActivityInfo.CONFIG_LAYOUT_DIRECTION,
            context.packageManager.getActivityInfo(ComponentName(context, ProbeActivity::class.java), 0).configChanges,
        )
        val controller = Robolectric.buildActivity(ProbeActivity::class.java).setup()
        val activity = controller.get()

        // When
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ar"))

        // Then
        assertEquals(listOf("ar"), activity.content.languages)
        assertEquals(View.LAYOUT_DIRECTION_RTL, activity.window.decorView.layoutDirection)
    }

    @Test
    fun `should open anew when its resources have lost the picked language, and only then`() {
        // Given
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("sr-Latn"))
        val activity = Robolectric.buildActivity(ProbeActivity::class.java).setup().get()

        // When / Then
        activity.onConfigurationChanged(Configuration(activity.resources.configuration))
        assertEquals(0, activity.recreations)
        activity.losePick()
        activity.onConfigurationChanged(Configuration(activity.resources.configuration))
        assertEquals(1, activity.recreations)
        activity.losePick(Locale.forLanguageTag("sr-Cyrl-RS"))
        activity.onConfigurationChanged(Configuration(activity.resources.configuration))
        assertEquals(2, activity.recreations)
    }

    @Test
    @Config(qualifiers = "fr", fontScale = 1.3f)
    fun `should show a call screen in the picked language and the person's font size`() {
        // Given
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("sr"))

        // When
        val configuration = Robolectric.buildActivity(PlainActivity::class.java).get().resources.configuration

        // Then
        assertEquals("sr", configuration.locales[0].language)
        assertEquals(1.3f, configuration.fontScale)
    }

    class PlainActivity : ComponentActivity() {
        override fun attachBaseContext(newBase: Context) {
            super.attachBaseContext(newBase)
            applyPickedLanguage()
        }
    }

    class ProbeActivity : LanguageAwareActivity() {
        lateinit var content: ProbeView
        var recreations = 0

        override fun recreate() {
            recreations++
        }

        @Suppress("DEPRECATION")
        fun losePick(to: Locale = Locale.FRENCH) = resources.updateConfiguration(Configuration(resources.configuration).apply { setLocale(to) }, null)

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_NyxKotlin)
            super.onCreate(savedInstanceState)
            content = ProbeView(this)
            setContentView(content)
        }
    }

    class ProbeView(context: Context) : View(context) {
        val languages = mutableListOf<String>()

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            languages += newConfig.locales[0].language
        }
    }
}
