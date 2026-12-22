package com.nyx.nyxchat.ui.settings

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The picker of the default timer for new chats words its own explainer, not the per-chat one, and
 * the Whistles tab is translated in the two languages that had left it in English.
 */
class DefaultTimerStringsTest {

    @Test
    fun `should word the default timer explainer apart from the per-chat one in every language`() {
        (listOf("values") + LOCALES.map { "values-$it" }).forEach { directory ->
            val text = strings(directory)
            val explainer = text["settings_privacy_default_timer_sheet_explainer"]
            assertTrue("$directory: the default timer explainer is missing", !explainer.isNullOrBlank())
            assertNotEquals("$directory: it repeats the per-chat explainer", text["chat_timer_explainer"], explainer)
        }
    }

    @Test
    fun `should translate the Whistles tab in Arabic and Persian`() {
        listOf("ar", "fa").forEach { locale ->
            val text = strings("values-$locale")
            listOf("nav_whistles", "whistles_title").forEach { key ->
                assertNotEquals("values-$locale: $key is still in English", "Whistles", text[key])
            }
        }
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
    }
}
