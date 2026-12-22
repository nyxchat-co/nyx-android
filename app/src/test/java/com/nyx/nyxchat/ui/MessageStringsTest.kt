package com.nyx.nyxchat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The words of selecting, deleting and forwarding messages: present in every
 * language the app ships, each its own text, and, for delete for everyone, worded as a request:
 * nothing says a message is gone for good.
 */
class MessageStringsTest {

    @Test
    fun `should carry every string and plural in every shipped language, none empty or left in English`() {
        val english = read("values")
        LOCALES.forEach { locale ->
            val translated = read("values-$locale")
            assertEquals("values-$locale: the same strings", english.strings.keys, translated.strings.keys)
            assertEquals("values-$locale: the same plurals", english.plurals.keys, translated.plurals.keys)
            translated.strings.forEach { (key, text) ->
                assertTrue("values-$locale: $key is empty", text.isNotBlank())
                // A pattern of placeholders and punctuation has no words to translate
                val words = english.strings[key].orEmpty().replace(Regex("%\\d\\$[sd]"), "").any { it.isLetter() }
                assertTrue("values-$locale: $key is still in English", !words || text != english.strings[key])
            }
            translated.plurals.forEach { (key, items) ->
                assertTrue("values-$locale: $key has no other form", "other" in items.keys)
                // "one" is only the number 1 in most languages, which may say it in words; in fr and pt it also covers 0, and in ru and sr 21, 31, ...
                items.filterKeys { it != "one" || locale in MANY_FORMS }.forEach { (quantity, text) ->
                    assertTrue("values-$locale: $key/$quantity keeps its count", Regex("%(\\d+\\$)?d").containsMatchIn(text))
                }
            }
        }
    }

    @Test
    fun `should give the languages with more forms the forms they need`() {
        listOf("ru", "sr").forEach { locale ->
            read("values-$locale").plurals.forEach { (key, items) ->
                assertEquals("values-$locale: $key", setOf("one", "few", "many", "other"), items.keys)
            }
        }
    }

    @Test
    fun `should word delete for everyone as a request in English`() {
        val text = read("values").strings.getValue("message_delete_for_everyone_supporting")

        assertTrue(text.startsWith("Asks the other Nyx apps"))
        FORBIDDEN.forEach { word -> assertFalse("the delete sheet must not say \"$word\"", text.contains(word, ignoreCase = true)) }
    }

    @Test
    fun `should never promise a secure or permanent delete in any string of the feature`() {
        val english = read("values").strings
        KEYS_ABOUT_DELETING.forEach { key ->
            FORBIDDEN.forEach { word -> assertFalse("$key says \"$word\"", english.getValue(key).contains(word, ignoreCase = true)) }
        }
    }

    @Test
    fun `should carry the words of reacting and editing in every language, the emoji slot kept`() {
        val keys = listOf(
            "chat_message_edited", "chat_edit_title", "chat_edit_cancel", "message_action_edit", "message_edit_refused",
            "message_react_with", "message_react_remove", "message_react_refused", "message_reactors_title", "message_reactors_action",
        )
        (listOf("") + LOCALES).forEach { locale ->
            val words = read(if (locale.isEmpty()) "values" else "values-$locale").strings
            keys.forEach { key -> assertTrue("values-$locale: $key is missing or blank", words[key]?.isNotBlank() == true) }
            assertTrue("values-$locale: message_react_with keeps the emoji", words.getValue("message_react_with").contains("%1\$s"))
        }
    }

    private class Words(val strings: Map<String, String>, val plurals: Map<String, Map<String, String>>)

    private fun read(directory: String): Words {
        val dir = listOf(File("src/main/res/$directory"), File("app/src/main/res/$directory")).first { it.isDirectory }
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(dir, "strings_messages.xml"))
        val strings = document.documentElement.getElementsByTagName("string").let { nodes ->
            (0 until nodes.length).map { nodes.item(it) as Element }
        }.associate { it.getAttribute("name") to it.textContent.replace("\\'", "'") }
        val plurals = document.documentElement.getElementsByTagName("plurals").let { nodes ->
            (0 until nodes.length).map { nodes.item(it) as Element }
        }.associate { plural ->
            val items = plural.getElementsByTagName("item")
            plural.getAttribute("name") to (0 until items.length).map { items.item(it) as Element }.associate { it.getAttribute("quantity") to it.textContent }
        }
        return Words(strings, plurals)
    }

    private companion object {
        val MANY_FORMS = setOf("fr", "pt", "ru", "sr")
        val LOCALES = listOf("de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")
        val FORBIDDEN = listOf("securely", "permanently", "erased", "forever", "guaranteed to")
        val KEYS_ABOUT_DELETING = listOf(
            "message_delete_for_me",
            "message_delete_for_me_supporting",
            "message_delete_whistle_supporting",
            "message_delete_for_everyone",
            "message_delete_for_everyone_supporting",
            "message_delete_everyone_refused",
        )
    }
}
