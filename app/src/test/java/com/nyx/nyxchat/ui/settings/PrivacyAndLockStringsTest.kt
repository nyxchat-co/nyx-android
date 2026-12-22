package com.nyx.nyxchat.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The copy of the incognito keyboard switch and of the no-screen-lock warning: written in English
 * and present in every language the app ships, each its own text and none empty.
 */
class PrivacyAndLockStringsTest {

    @Test
    fun `should carry every new string in every shipped language, none empty or left in English`() {
        val english = strings("values")
        KEYS.forEach { key -> assertTrue("values: $key", !english[key].isNullOrBlank()) }

        LOCALES.forEach { locale ->
            val translated = strings("values-$locale")
            KEYS.forEach { key ->
                val text = translated[key]
                assertTrue("values-$locale: $key is missing or empty", !text.isNullOrBlank())
                assertTrue("values-$locale: $key is still in English", text != english[key])
            }
        }
    }

    @Test
    fun `should word the warning as a warning about the lock, with no organisation or person in it`() {
        val english = strings("values")

        assertEquals("No screen lock", english["settings_security_no_screen_lock"])
        assertEquals("Open security settings", english["settings_security_no_screen_lock_action"])
        assertEquals("Incognito keyboard", english["settings_privacy_incognito_keyboard"])
    }

    /** Every `<string>` of one resource directory, by name, across all of its files. */
    private fun strings(directory: String): Map<String, String> {
        val dir = listOf(File("src/main/res/$directory"), File("app/src/main/res/$directory")).first { it.isDirectory }
        val factory = DocumentBuilderFactory.newInstance()
        return dir.listFiles { file -> file.name.startsWith("strings") && file.extension == "xml" }.orEmpty()
            .flatMap { file ->
                val nodes = factory.newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
                (0 until nodes.length).map { nodes.item(it) as Element }
            }
            .associate { it.getAttribute("name") to it.textContent }
    }

    private companion object {
        val LOCALES = listOf("ar", "de", "es", "fa", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")

        val KEYS = listOf(
            "settings_privacy_incognito_keyboard",
            "settings_privacy_incognito_keyboard_description",
            "settings_privacy_incognito_keyboard_state_on",
            "settings_privacy_incognito_keyboard_state_off",
            "settings_privacy_screen_security",
            "settings_privacy_screen_security_description",
            "settings_security_no_screen_lock",
            "settings_security_no_screen_lock_description",
            "settings_security_no_screen_lock_action",
        )
    }
}
