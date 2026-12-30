package com.nyx.nyxchat.ui.whistles

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A whistle is an «обращение» in Russian. «Сообщения» is what Messages is called, so a tab or a title
 * with that word cannot be told apart from it, and the English «Whistle» is not left in a sentence.
 */
class WhistleRussianNameTest {

    @Test
    fun `should name the Whistles tab, its title and its empty state by their own word`() {
        val russian = russian()

        assertEquals("Обращения", russian["nav_whistles"])
        assertEquals("Обращения", russian["whistles_title"])
        assertEquals("Нет обращений", russian["content_desc_no_whistles"])
    }

    @Test
    fun `should leave the English name in no Russian text`() {
        // The English word is part of no Russian sentence; a resource name or a username is not a text.
        val left = russian().filterValues { Regex("[Ww]histles?\\b|[Вв]истл").containsMatchIn(it) }

        assertEquals(emptyMap<String, String>(), left)
    }

    private fun russian(): Map<String, String> {
        val dir = listOf(File("src/main/res/values-ru"), File("app/src/main/res/values-ru")).first { it.isDirectory }
        val factory = DocumentBuilderFactory.newInstance()
        return dir.listFiles { file -> file.name.startsWith("strings") && file.extension == "xml" }.orEmpty()
            .flatMap { file ->
                val nodes = factory.newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
                (0 until nodes.length).map { nodes.item(it) as Element }
            }
            .associate { it.getAttribute("name") to it.textContent }
    }
}
