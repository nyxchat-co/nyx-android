package com.nyx.nyxchat.ui.chat

import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.ui.platform.DurationWidth
import com.nyx.nyxchat.ui.platform.inAppScript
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

    @Test
    fun `should read the timer line grammatically for 1, 2, 5 and 21 weeks in every language`() {
        val weeks = listOf(1, 2, 5, 21)
        val found = ALL_LOCALES.associateWith { tag ->
            val directory = if (tag == "en") "values" else "values-$tag"
            val line = strings(directory).getValue("chat_timer_set_unknown")
            weeks.map { count ->
                val locale = Locale.forLanguageTag(tag).inAppScript()
                String.format(locale, line, SystemLineText.duration(locale, count * 604_800))
            }
        }
        assertEquals(EXPECTED_TIMER_LINES, found)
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
        val ALL_LOCALES = listOf("en", "ar", "de", "es", "fa", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")
        val EXPECTED_TIMER_LINES: Map<String, List<String>> = mapOf(
            "en" to listOf(
                "Messages now disappear after 1 week.",
                "Messages now disappear after 2 weeks.",
                "Messages now disappear after 5 weeks.",
                "Messages now disappear after 21 weeks.",
            ),
            "ar" to listOf(
                "أصبح اختفاء الرسائل مضبوطًا الآن: أسبوع.",
                "أصبح اختفاء الرسائل مضبوطًا الآن: أسبوعان.",
                "أصبح اختفاء الرسائل مضبوطًا الآن: ٥ أسابيع.",
                "أصبح اختفاء الرسائل مضبوطًا الآن: ٢١ أسبوعًا.",
            ),
            "de" to listOf(
                "Verschwindende Nachrichten sind jetzt auf 1 Woche festgelegt.",
                "Verschwindende Nachrichten sind jetzt auf 2 Wochen festgelegt.",
                "Verschwindende Nachrichten sind jetzt auf 5 Wochen festgelegt.",
                "Verschwindende Nachrichten sind jetzt auf 21 Wochen festgelegt.",
            ),
            "es" to listOf(
                "Los mensajes ahora desaparecen después de 1 semana.",
                "Los mensajes ahora desaparecen después de 2 semanas.",
                "Los mensajes ahora desaparecen después de 5 semanas.",
                "Los mensajes ahora desaparecen después de 21 semanas.",
            ),
            "fa" to listOf(
                "اکنون پیام‌ها پس از ۱ هفته ناپدید می‌شوند.",
                "اکنون پیام‌ها پس از ۲ هفته ناپدید می‌شوند.",
                "اکنون پیام‌ها پس از ۵ هفته ناپدید می‌شوند.",
                "اکنون پیام‌ها پس از ۲۱ هفته ناپدید می‌شوند.",
            ),
            "fr" to listOf(
                "Les messages disparaissent désormais après 1 semaine.",
                "Les messages disparaissent désormais après 2 semaines.",
                "Les messages disparaissent désormais après 5 semaines.",
                "Les messages disparaissent désormais après 21 semaines.",
            ),
            "it" to listOf(
                "I messaggi ora scompaiono dopo 1 settimana.",
                "I messaggi ora scompaiono dopo 2 settimane.",
                "I messaggi ora scompaiono dopo 5 settimane.",
                "I messaggi ora scompaiono dopo 21 settimane.",
            ),
            "ja" to listOf(
                "メッセージは 1 週間後に消えます。",
                "メッセージは 2 週間後に消えます。",
                "メッセージは 5 週間後に消えます。",
                "メッセージは 21 週間後に消えます。",
            ),
            "ko" to listOf(
                "이제 메시지는 1주 후에 사라집니다.",
                "이제 메시지는 2주 후에 사라집니다.",
                "이제 메시지는 5주 후에 사라집니다.",
                "이제 메시지는 21주 후에 사라집니다.",
            ),
            "pt" to listOf(
                "As mensagens agora desaparecem após 1 semana.",
                "As mensagens agora desaparecem após 2 semanas.",
                "As mensagens agora desaparecem após 5 semanas.",
                "As mensagens agora desaparecem após 21 semanas.",
            ),
            "ru" to listOf(
                "Исчезновение сообщений теперь настроено: 1 неделя.",
                "Исчезновение сообщений теперь настроено: 2 недели.",
                "Исчезновение сообщений теперь настроено: 5 недель.",
                "Исчезновение сообщений теперь настроено: 21 неделя.",
            ),
            "sr" to listOf(
                "Nestajanje poruka je sada podešeno: 1 nedelja.",
                "Nestajanje poruka je sada podešeno: 2 nedelje.",
                "Nestajanje poruka je sada podešeno: 5 nedelja.",
                "Nestajanje poruka je sada podešeno: 21 nedelja.",
            ),
            "zh" to listOf(
                "消息现在会在 1周后消失。",
                "消息现在会在 2周后消失。",
                "消息现在会在 5周后消失。",
                "消息现在会在 21周后消失。",
            ),
        )
    }
}
