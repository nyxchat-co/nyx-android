package com.nyx.nyxchat.ui.chat

import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.ui.platform.DurationWidth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The words of a system line: a duration in the largest whole unit, the six sentences in the
 * device's language, and all 11 locales carrying every sentence with the arguments it takes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class SystemLineTextTest {

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun `should write a duration in the largest whole unit`() {
        assertEquals("30 seconds", SystemLineText.duration(Locale.ENGLISH, 30))
        assertEquals("90 seconds", SystemLineText.duration(Locale.ENGLISH, 90))
        assertEquals("2 minutes", SystemLineText.duration(Locale.ENGLISH, 120))
        assertEquals("1 hour", SystemLineText.duration(Locale.ENGLISH, 3_600))
        assertEquals("1 day", SystemLineText.duration(Locale.ENGLISH, 86_400))
        assertEquals("36 hours", SystemLineText.duration(Locale.ENGLISH, 129_600))
        assertEquals("1 week", SystemLineText.duration(Locale.ENGLISH, 604_800))
        assertEquals("4 weeks", SystemLineText.duration(Locale.ENGLISH, 2_419_200))
    }

    @Test
    fun `should abbreviate a duration for the chat list`() {
        assertEquals("5 min", SystemLineText.duration(Locale.ENGLISH, 300, DurationWidth.SHORT))
        assertEquals("1 wk", SystemLineText.duration(Locale.ENGLISH, 604_800, DurationWidth.SHORT))
    }

    @Test
    fun `should write the duration in the language it is asked for`() {
        assertEquals("1 Tag", SystemLineText.duration(Locale.GERMAN, 86_400))
    }

    @Test
    fun `should say who set the timer and for how long`() {
        val set = SystemLine.TimerChanged(86_400, "did")

        assertEquals("You set messages to disappear after 1 day.", SystemLineText.of(context, Locale.ENGLISH, set, byName = null, byOwn = true))
        assertEquals("Ana set messages to disappear after 1 day.", SystemLineText.of(context, Locale.ENGLISH, set, byName = "Ana", byOwn = false))
        assertEquals("Messages now disappear after 1 day.", SystemLineText.of(context, Locale.ENGLISH, set, byName = null, byOwn = false))
    }

    @Test
    fun `should say who turned the timer off`() {
        val off = SystemLine.TimerChanged(0, null)

        assertEquals("You turned off disappearing messages.", SystemLineText.of(context, Locale.ENGLISH, off, byName = null, byOwn = true))
        assertEquals("Ana turned off disappearing messages.", SystemLineText.of(context, Locale.ENGLISH, off, byName = "Ana", byOwn = false))
        assertEquals("Disappearing messages are off.", SystemLineText.of(context, Locale.ENGLISH, off, byName = null, byOwn = false))
    }

    @Test
    fun `should word each membership line`() {
        val joined = SystemLine.MemberChanged(SystemLine.MemberEvent.JOINED, "did", null)
        val left = SystemLine.MemberChanged(SystemLine.MemberEvent.LEFT, "did", null)
        val removed = SystemLine.MemberChanged(SystemLine.MemberEvent.REMOVED, "did", "by")
        // line, byOwn, member name, remover name, sentence
        listOf(
            listOf(joined, false, "Bob", null, "Bob joined the group."),
            listOf(left, false, "Bob", null, "Bob left the group."),
            listOf(removed, true, "Bob", "Alice", "You removed Bob from the group."),
            listOf(removed, false, "Bob", "Carol", "Carol removed Bob from the group."),
        ).forEach { (line, byOwn, member, by, expected) ->
            assertEquals(
                expected,
                SystemLineText.of(context, Locale.ENGLISH, line as SystemLine, byName = by as String?, byOwn = byOwn as Boolean, memberName = member as String),
            )
        }
    }

    @Test
    fun `should carry every sentence in all 11 locales with the arguments it takes`() {
        val arguments = mapOf(
            "chat_timer_set_you" to setOf(1),
            "chat_timer_set_other" to setOf(1, 2),
            "chat_timer_set_unknown" to setOf(1),
            "chat_timer_off_you" to emptySet(),
            "chat_timer_off_other" to setOf(1),
            "chat_timer_off_unknown" to emptySet(),
            "group_member_joined" to setOf(1),
            "group_member_left" to setOf(1),
            "group_member_removed_you" to setOf(1),
            "group_member_removed_other" to setOf(1, 2),
        )
        (listOf("values") + LOCALES.map { "values-$it" }).forEach { directory ->
            val strings = strings(directory)
            arguments.forEach { (key, expected) ->
                val text = strings[key]
                assertTrue("$directory is missing $key", text != null)
                val found = Regex("%(\\d)\\$" + "s").findAll(text!!).map { it.groupValues[1].toInt() }.toSet()
                assertEquals("$directory $key arguments", expected, found)
                assertFalse("$directory $key is empty", text.isBlank())
            }
        }
    }

    private fun strings(directory: String): Map<String, String> {
        val dir = listOf(File("src/main/res/$directory"), File("app/src/main/res/$directory")).first { it.isDirectory }
        val factory = DocumentBuilderFactory.newInstance()
        return dir.listFiles { file -> file.name.startsWith("strings") && file.extension == "xml" }.orEmpty()
            .flatMap { file ->
                val nodes = factory.newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
                (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }
            }
            .associate { it.getAttribute("name") to it.textContent.replace("\\'", "'") }
    }

    private companion object {
        val LOCALES = listOf("de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")
    }
}
