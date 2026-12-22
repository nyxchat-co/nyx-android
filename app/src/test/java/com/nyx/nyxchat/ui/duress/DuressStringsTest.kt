package com.nyx.nyxchat.ui.duress

import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The copy of the duress PIN: present in every language the app ships, each its own text, with the
 * same placeholders as the English, and each one used by the code so none is left behind.
 */
class DuressStringsTest {

    @Test
    fun `should carry every duress string in every shipped language, none empty or left in English`() {
        val english = strings("values")

        KEYS.forEach { key -> assertTrue("values: $key is missing", !english[key].isNullOrBlank()) }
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
    fun `should keep the placeholders of the English text in every language`() {
        val english = strings("values")

        LOCALES.forEach { locale ->
            val translated = strings("values-$locale")
            KEYS.forEach { key ->
                assertEquals("values-$locale: $key", placeholders(english.getValue(key)), placeholders(translated.getValue(key)))
            }
        }
    }

    @Test
    fun `should word the explainer as the design does`() {
        assertEquals(
            "Typing this PIN instead of your own erases Nyx on this phone for good and leaves the app as if newly installed.",
            strings("values")["duress_pin_explainer"],
        )
        assertEquals("A second PIN that erases Nyx on this phone", strings("values")["settings_security_duress_pin_description"])
    }

    @Test
    fun `should use every duress string in the code`() {
        val sources = LayerSources.sources("").filter { it.extension == "kt" }.joinToString("\n") { it.readText() }

        KEYS.forEach { key -> assertTrue("$key is not used", sources.contains("R.string.$key")) }
    }

    private fun placeholders(text: String): List<String> = Regex("%\\d?\\$?[ds]").findAll(text).map { it.value }.sorted().toList()

    /** Every `<string>` of one resource directory, by name, across all of its files. */
    private fun strings(directory: String): Map<String, String> {
        val dir = listOf(File("src/main/res/$directory"), File("app/src/main/res/$directory")).first { it.isDirectory }
        val factory = DocumentBuilderFactory.newInstance()
        return dir.listFiles { file -> file.name.startsWith("strings") && file.extension == "xml" }.orEmpty()
            .flatMap { file ->
                val nodes = factory.newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
                (0 until nodes.length).map { index -> (nodes.item(index) as Element).let { it.getAttribute("name") to it.textContent } }
            }
            .toMap()
    }

    private companion object {
        val LOCALES = listOf("de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")

        val KEYS = listOf(
            "settings_security_duress_pin",
            "settings_security_duress_pin_description",
            "duress_pin_title",
            "duress_pin_explainer",
            "duress_pin_biometric_note",
            "duress_pin_step_up_subtitle",
            "duress_pin_status_on",
            "duress_pin_turn_off",
            "duress_pin_error_same_as_pin",
            "change_pin_duress_cleared",
        )
    }
}
