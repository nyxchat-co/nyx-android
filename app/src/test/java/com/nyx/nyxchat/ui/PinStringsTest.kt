package com.nyx.nyxchat.ui

import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The copy of the PIN entry and the step-up prompt: present in every language the
 * app ships, each its own text with the same placeholders as the English, and each one used by the
 * code, so none is left behind when a screen changes.
 */
class PinStringsTest {

    @Test
    fun `should carry every PIN string in every shipped language, none empty or left in English`() {
        val english = strings("values")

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
    fun `should drop the digits-only error that longer PINs made untrue`() {
        (listOf("values") + LOCALES.map { "values-$it" }).forEach { directory ->
            val text = strings(directory)
            assertTrue("$directory: error_pin_digits_only is gone", !text.containsKey("error_pin_digits_only"))
        }
    }

    @Test
    fun `should use every PIN string in the code`() {
        val sources = LayerSources.sources("").filter { it.extension == "kt" }.joinToString("\n") { it.readText() }

        KEYS.forEach { key ->
            assertTrue("$key is not used", sources.contains("R.string.$key"))
        }
    }

    private fun placeholders(text: String): List<String> = Regex("%\\d?\\$?[ds]").findAll(text).map { it.value }.sorted().toList()

    /** Every `<string>` of one resource directory, by name, across all of its files. */
    private fun strings(directory: String): Map<String, String> {
        val dir = listOf(File("src/main/res/$directory"), File("app/src/main/res/$directory")).first { it.isDirectory }
        val factory = DocumentBuilderFactory.newInstance()
        return dir.listFiles { file -> file.name.startsWith("strings") && file.extension == "xml" }.orEmpty()
            .flatMap { file ->
                val nodes = factory.newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
                (0 until nodes.length).map { nodes.item(it) as Element }
            }
            .associate { it.getAttribute("name") to it.textContent.replace("\\'", "'") }
    }

    private companion object {
        val KEYS = listOf(
            "pin_entry_continue",
            "pin_step_up_title",
            "pin_step_up_subtitle",
            "pin_step_up_error_failed",
        )

        val LOCALES = listOf("de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")
    }
}
