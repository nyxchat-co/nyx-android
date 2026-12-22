package com.nyx.nyxchat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The failure messages of `strings_error_handling.xml`: every one is present in every shipped
 * language, none empty or left in English, with the placeholders of the English text; and the
 * biometric start failure carries no class name or other argument.
 */
class ErrorHandlingStringsTest {

    @Test
    fun `every error string is in every shipped language, not empty and not in English`() {
        val english = strings("values")
        val keys = errorKeys()
        assertTrue("No error strings found", keys.isNotEmpty())

        LOCALES.forEach { locale ->
            val translated = strings("values-$locale")
            keys.forEach { key ->
                val text = translated[key]
                assertTrue("values-$locale: $key is missing or empty", !text.isNullOrBlank())
                assertTrue("values-$locale: $key is still in English", text != english[key])
                assertEquals("values-$locale: $key changes the placeholders", placeholders(english.getValue(key)), placeholders(text!!))
            }
        }
    }

    @Test
    fun `the biometric start failure takes no argument in any language`() {
        (listOf("values") + LOCALES.map { "values-$it" }).forEach { directory ->
            val text = strings(directory).getValue("biometric_error_start_failed")
            assertFalse("$directory: biometric_error_start_failed has an argument", text.contains('%'))
        }
    }

    @Test
    fun `the attempts plural has a text for every quantity each language uses`() {
        val english = plurals("values").getValue("login_pin_attempts_remaining")
        assertTrue(english.keys.containsAll(setOf("one", "other")))
        LOCALES.forEach { locale ->
            val translated = plurals("values-$locale")["login_pin_attempts_remaining"]
            assertTrue("values-$locale: login_pin_attempts_remaining is missing", translated != null)
            assertTrue("values-$locale: login_pin_attempts_remaining has no 'other'", !translated!!["other"].isNullOrBlank())
            translated.values.forEach { assertTrue("values-$locale: a plural item has no count", it.contains("%d")) }
        }
    }

    private fun errorKeys(): List<String> {
        val file = resDir("values").resolve("strings_error_handling.xml")
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
        return (0 until nodes.length).map { (nodes.item(it) as Element).getAttribute("name") }
    }

    private fun placeholders(text: String): List<String> = Regex("%(\\d\\$)?[sdf]").findAll(text).map { it.value.replace(Regex("^%\\d\\$"), "%") }.sorted().toList()

    private fun resDir(directory: String): File = listOf(File("src/main/res/$directory"), File("app/src/main/res/$directory")).first { it.isDirectory }

    private fun xmlFiles(directory: String): List<File> = resDir(directory).listFiles { file -> file.name.startsWith("strings") && file.extension == "xml" }.orEmpty().toList()

    /** Every `<string>` of one resource directory, by name, across all of its files. */
    private fun strings(directory: String): Map<String, String> {
        val factory = DocumentBuilderFactory.newInstance()
        return xmlFiles(directory).flatMap { file ->
            val nodes = factory.newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as Element }
        }.associate { it.getAttribute("name") to it.textContent.replace("\\'", "'") }
    }

    /** Every `<plurals>` by name, as quantity to text. */
    private fun plurals(directory: String): Map<String, Map<String, String>> {
        val factory = DocumentBuilderFactory.newInstance()
        return xmlFiles(directory).flatMap { file ->
            val nodes = factory.newDocumentBuilder().parse(file).documentElement.getElementsByTagName("plurals")
            (0 until nodes.length).map { nodes.item(it) as Element }
        }.associate { plural ->
            val items = plural.getElementsByTagName("item")
            plural.getAttribute("name") to (0 until items.length).associate {
                val item = items.item(it) as Element
                item.getAttribute("quantity") to item.textContent
            }
        }
    }

    private companion object {
        val LOCALES = listOf("de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")
    }
}
