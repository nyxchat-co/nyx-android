package com.nyx.nyxchat.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The words of the scanner's waiting and expired connection: present in every language the app
 * ships, none empty and none left in English.
 */
class PendingConnectionStringsTest {

    @Test
    fun `should carry the waiting and expired copy in every shipped language, none left in English`() {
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

    private fun strings(directory: String): Map<String, String> {
        val dir = listOf(File("src/main/res/$directory"), File("app/src/main/res/$directory")).first { it.isDirectory }
        val factory = DocumentBuilderFactory.newInstance()
        return dir.listFiles { file -> file.name.startsWith("strings") && file.extension == "xml" }.orEmpty()
            .flatMap { file ->
                val nodes = factory.newDocumentBuilder().parse(file).getElementsByTagName("string")
                (0 until nodes.length).map { (nodes.item(it) as Element).let { e -> e.getAttribute("name") to e.textContent } }
            }.toMap()
    }

    private companion object {
        val KEYS = listOf("connection_status_waiting", "connection_status_expired", "connection_waiting_banner", "connection_expired_banner")
        val LOCALES = listOf("de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")
    }
}
