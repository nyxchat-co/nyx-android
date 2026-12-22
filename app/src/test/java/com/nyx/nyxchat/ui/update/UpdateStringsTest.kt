package com.nyx.nyxchat.ui.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The copy of the update sheet, the composer's read-only line and the clock banner: written in
 * English with the agreed wording, present in every language the app ships, each its own text.
 */
class UpdateStringsTest {

    @Test
    fun `should carry every string in every shipped language, none empty or left in English`() {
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
    fun `should word the clock banner as agreed`() {
        assertEquals("Your phone's time looks wrong — set it to automatic", strings("values")["clock_fault_message"])
    }

    @Test
    fun `should say the old build can neither send nor receive`() {
        assertEquals(
            "This version of Nyx can no longer send or receive messages. Your old chats and export stay open. Update to use Nyx again.",
            strings("values")["update_required_message"],
        )
        assertEquals("Update Nyx to send and receive messages", strings("values")["update_required_composer_line"])
    }

    @Test
    fun `should leave the store link to the code, which picks it by channel`() {
        assertFalse(strings("values").containsKey("update_store_link"))
    }

    private fun resDirectory(directory: String): File = listOf(File("src/main/res/$directory"), File("app/src/main/res/$directory")).first { it.isDirectory }

    /** Every `<string>` of one resource directory, by name, across all of its files. */
    private fun strings(directory: String): Map<String, String> {
        val factory = DocumentBuilderFactory.newInstance()
        return resDirectory(directory).listFiles { file -> file.name.startsWith("strings") && file.extension == "xml" }.orEmpty()
            .flatMap { file ->
                val nodes = factory.newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
                (0 until nodes.length).map { nodes.item(it) as Element }
            }
            // aapt reads `\'` as the apostrophe it escapes
            .associate { it.getAttribute("name") to it.textContent.replace("\\'", "'") }
    }

    private companion object {
        val KEYS = listOf(
            "update_required_title",
            "update_required_message",
            "update_required_action",
            "update_required_read_only",
            "update_required_composer_line",
            "update_urgent_message",
            "clock_fault_message",
            "clock_fault_action",
        )
        val LOCALES = listOf("de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")
    }
}
