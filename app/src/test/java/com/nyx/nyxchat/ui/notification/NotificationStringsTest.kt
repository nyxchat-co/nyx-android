package com.nyx.nyxchat.ui.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pins the notification copy: the English texts are the fixed strings of `docs/protocols/push.md`
 * and `docs/protocols/attachments.md`, "On the device" word for word, and every language the app ships carries every
 * notification string, the Privacy section's copy and the attachments' message copy, so no locale
 * falls back to English on the lock screen, in Settings or in a group's fallback line.
 */
class NotificationStringsTest {

    @Test
    fun `should use the fixed English texts of the design`() {
        val english = strings("values")

        assertFalse("a chat notification has no text of its own", english.containsKey("notification_chat_message"))
        assertFalse("a whistle notification has no text of its own", english.containsKey("notification_whistle_message"))
        assertEquals("New connection", english["notification_connection"])
        assertEquals("New message", english["notification_new_message"])
        assertEquals("Incoming call", english["notification_incoming_call"])
    }

    @Test
    fun `should use the three fixed transfer texts of the attachments design`() {
        val english = strings("values")

        assertEquals("Preparing attachment", english["notification_transfer_preparing"])
        assertEquals("Sending attachment", english["notification_transfer_sending"])
        assertEquals("Downloading attachment", english["notification_transfer_downloading"])
    }

    @Test
    fun `should translate every notification and privacy string into every shipped language`() {
        val keys = strings("values").keys.filter { key -> TRANSLATED_PREFIXES.any(key::startsWith) }.toSet()
        assertTrue("found only ${keys.size} keys", keys.size >= MIN_KEYS)

        val missing = LOCALES.flatMap { locale ->
            (keys - strings("values-$locale").keys).map { "values-$locale: $it" }
        }

        assertEquals("missing translations:\n" + missing.joinToString("\n"), emptyList<String>(), missing)
    }

    /** Every `<string>` of one resource directory, by name, across all of its files. */
    private fun strings(directory: String): Map<String, String> {
        val dir = File(resRoot(), directory)
        val factory = DocumentBuilderFactory.newInstance()
        return dir.listFiles { file -> file.name.startsWith("strings") && file.extension == "xml" }.orEmpty()
            .flatMap { file ->
                val nodes = factory.newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
                (0 until nodes.length).map { nodes.item(it) as Element }
            }
            .associate { it.getAttribute("name") to it.textContent }
    }

    /** Gradle runs unit tests from the module directory; an IDE may run them from the repository root. */
    private fun resRoot(): File = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    private companion object {
        val LOCALES = listOf("de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")

        val TRANSLATED_PREFIXES = listOf("notification_", "settings_privacy_", "attachment_")

        /** Three notification texts, the call text, five channel names and the Privacy section. */
        const val MIN_KEYS = 15
    }
}
