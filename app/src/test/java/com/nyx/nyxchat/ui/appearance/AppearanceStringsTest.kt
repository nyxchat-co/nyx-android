package com.nyx.nyxchat.ui.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The words of the palette choice, in every language the app ships, each its own text. */
class AppearanceStringsTest {

    @Test
    fun `English words the choice as the design does`() {
        val english = strings("values")

        assertEquals("Appearance", english["appearance_settings_section"])
        assertEquals("Dark", english["appearance_theme_dark"])
        assertEquals("Light", english["appearance_theme_light"])
        assertEquals("System", english["appearance_theme_system"])
        assertEquals("Continue", english["appearance_setup_continue"])
    }

    @Test
    fun `every shipped language carries every string, none empty and none left in English`() {
        val english = strings("values")

        LOCALES.forEach { locale ->
            val translated = strings("values-$locale")
            KEYS.forEach { key ->
                val text = translated[key]
                assertTrue("values-$locale: $key is missing or empty", !text.isNullOrBlank())
                // "System" is the German word as well
                if (!(locale == "de" && key == "appearance_theme_system")) {
                    assertTrue("values-$locale: $key is still in English", text != english[key])
                }
            }
        }
    }

    @Test
    fun `the three cards are told apart in every language`() {
        (listOf("values") + LOCALES.map { "values-$it" }).forEach { directory ->
            val labels = strings(directory).filterKeys { it in CARD_KEYS }.values
            assertEquals("$directory: the three labels differ", CARD_KEYS.size, labels.toSet().size)
        }
    }

    private fun strings(directory: String): Map<String, String> {
        val dir = listOf(File("src/main/res/$directory"), File("app/src/main/res/$directory")).first { it.isDirectory }
        val file = File(dir, "strings_appearance.xml")
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            // aapt reads `\'` as the apostrophe it escapes
            .associate { it.getAttribute("name") to it.textContent.replace("\\'", "'") }
    }

    private companion object {
        val LOCALES = listOf("de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")
        val CARD_KEYS = setOf("appearance_theme_dark", "appearance_theme_light", "appearance_theme_system")
        val KEYS = listOf(
            "appearance_settings_section",
            "appearance_theme_dark",
            "appearance_theme_light",
            "appearance_theme_system",
            "appearance_setup_title",
            "appearance_setup_subtitle",
            "appearance_setup_continue",
        )
    }
}
