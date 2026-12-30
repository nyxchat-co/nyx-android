package com.nyx.nyxchat.ui

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.text.format.DateUtils
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.localization.LocaleManager
import com.nyx.nyxchat.domain.model.SupportedLanguages
import com.nyx.nyxchat.ui.platform.formatFileSize
import com.nyx.nyxchat.ui.platform.formatRelativeMinutes
import com.nyx.nyxchat.ui.platform.formatShortDateTime
import com.nyx.nyxchat.ui.platform.formatShortDateWithYear
import com.nyx.nyxchat.ui.platform.formatTimeOfDay
import com.nyx.nyxchat.ui.platform.inAppScript
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import android.app.LocaleManager as SystemLocaleManager

/** Nyx's Serbian is Latin, everywhere. A bare `sr` is Cyrillic to Android, so the app asks for `sr-Latn`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SerbianLatinTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val default = Locale.getDefault()
    private val december30 = LocalDateTime.of(2025, 12, 30, 15, 5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @After
    fun tearDown() {
        Locale.setDefault(default)
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }

    @Test
    fun `no Serbian string has a Cyrillic letter`() {
        val cyrillic = File("src/main/res/values-sr").listFiles()!!.flatMap { file ->
            file.readLines().filter { CYRILLIC.containsMatchIn(it) }.map { "${file.name}: ${it.trim()}" }
        }

        assertEquals(emptyList<String>(), cyrillic)
    }

    @Test
    fun `every Serbian locale reads the Serbian strings`() {
        listOf("sr", "sr-RS", "sr-Latn", "sr-Latn-RS", "sr-Cyrl-RS").forEach { tag ->
            assertEquals(tag, "Nova poruka", context.speaking(tag).getString(R.string.notification_new_message))
        }
    }

    @Test
    fun `the Latin request writes names, months and the system's and libraries' texts in Latin`() {
        val serbian = context.speaking("sr-Latn")

        listOf(
            serbian.getString(android.R.string.copy),
            serbian.getString(android.R.string.paste),
            serbian.getString(androidx.appcompat.R.string.abc_action_mode_done),
            Locale.ENGLISH.getDisplayLanguage(Locale.forLanguageTag("sr-Latn")),
            Locale.GERMANY.getDisplayCountry(Locale.forLanguageTag("sr-Latn")),
        ).forEach(::assertLatin)
    }

    @Test
    @Config(sdk = [32])
    fun `picking Serbian asks for Latin, and another language stays as picked`() {
        listOf("sr" to "sr-Latn", "ru" to "ru", "en" to "en").forEach { (code, tag) ->
            LocaleManager(context).setAppLocale(code)

            assertEquals(tag, AppCompatDelegate.getApplicationLocales().toLanguageTags())
        }
    }

    @Test
    fun `a bare or Cyrillic Serbian the system holds for the app is moved to Latin, and nothing else is`() {
        val system = context.getSystemService(SystemLocaleManager::class.java)
        listOf("sr" to "sr-Latn", "sr-Cyrl-RS" to "sr-Latn-RS", "sr-Latn-RS" to "sr-Latn-RS", "ru" to "ru", "" to "").forEach { (held, expected) ->
            system.applicationLocales = LocaleList.forLanguageTags(held)

            LocaleManager(context).moveSerbianToLatin()

            assertEquals(held, expected, system.applicationLocales.toLanguageTags())
        }
    }

    @Test
    fun `dates, times and sizes are Latin whatever Serbian the phone is set to`() {
        listOf("sr", "sr-RS", "sr-Cyrl-RS", "sr-Latn").forEach { tag ->
            Locale.setDefault(Locale.forLanguageTag(tag))
            val phone = context.speaking(tag)

            val date = formatShortDateTime(phone, december30)
            assertTrue("$tag: $date", "dec" in date)
            listOf(
                date,
                formatShortDateWithYear(phone, december30),
                formatRelativeMinutes(december30, december30 + DateUtils.DAY_IN_MILLIS * 30),
                formatRelativeMinutes(december30, december30 + DateUtils.MINUTE_IN_MILLIS * 5),
                formatTimeOfDay(phone, december30),
                formatFileSize(phone, 1_500_000),
            ).forEach(::assertLatin)
            assertEquals(tag, Locale.forLanguageTag(tag), Locale.getDefault())
        }
    }

    @Test
    fun `the system is offered each of the app's languages, Serbian as Latin and as the bare tag of earlier picks`() {
        val offered = Regex("<locale android:name=\"([^\"]+)\"").findAll(File("src/main/res/xml/locales_config.xml").readText()).map { it.groupValues[1] }.toList()

        assertEquals((SupportedLanguages.ALL.map { Locale.forLanguageTag(it.code).inAppScript().toLanguageTag() } + "sr").sorted(), offered.sorted())
    }

    private fun Context.speaking(tag: String): Context = createConfigurationContext(
        Configuration(resources.configuration).apply { setLocales(LocaleList.forLanguageTags(tag)) },
    )

    private fun assertLatin(text: String) = assertTrue(text, text.isNotBlank() && !CYRILLIC.containsMatchIn(text))

    private companion object {
        val CYRILLIC = Regex("\\p{IsCyrillic}")
    }
}
