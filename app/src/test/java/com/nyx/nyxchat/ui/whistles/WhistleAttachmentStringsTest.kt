package com.nyx.nyxchat.ui.whistles

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.WhistleAttachmentWarning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pins the three warnings of the source app (`docs/protocols/attachments.md`), the modal they are shown in,
 * and what the source is told about the organisation's answer: the English texts as the
 * design writes them, every language the app ships carrying each of them, none left empty or in
 * English, and each [WhistleAttachmentWarning] shown with its own.
 */
class WhistleAttachmentStringsTest {

    @Test
    fun `should use the English texts of the design`() {
        val english = strings("values")

        assertEquals("A photo can identify your phone and where it was taken; screenshots show your screen size.", english[PHOTO])
        assertEquals(
            "What survives inside the file: author names, edit history and comments, embedded images with their EXIF, printer tracking dots, and the content itself.",
            english[DOCUMENT],
        )
        assertEquals("Your voice can identify you", english[VOICE])
        assertEquals("The organisation doesn't accept this file", english[NOT_ACCEPTED].unescaped())
        assertEquals("Couldn't be opened by the organisation", english[UNOPENABLE].unescaped())
    }

    @Test
    fun `should translate the not-accepted line into every shipped language, as its own text`() {
        val english = strings("values")

        LOCALES.forEach { locale ->
            val text = strings("values-$locale")[NOT_ACCEPTED]
            assertTrue("values-$locale: $NOT_ACCEPTED is missing or empty", !text.isNullOrBlank())
            assertTrue("values-$locale: $NOT_ACCEPTED is still in English", text != english[NOT_ACCEPTED])
        }
    }

    @Test
    fun `should translate every warning into every shipped language`() {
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
    fun `should give each warning its own text`() {
        assertEquals(R.string.attachment_whistle_warning_photo, whistleAttachmentWarningText(WhistleAttachmentWarning.PHOTO))
        assertEquals(R.string.attachment_whistle_warning_document, whistleAttachmentWarningText(WhistleAttachmentWarning.DOCUMENT))
        assertEquals(R.string.attachment_whistle_warning_voice, whistleAttachmentWarningText(WhistleAttachmentWarning.VOICE))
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

    /** The text as Android shows it: an escaped apostrophe is a plain one. */
    private fun String?.unescaped(): String? = this?.replace("\\'", "'")

    /** Gradle runs unit tests from the module directory; an IDE may run them from the repository root. */
    private fun resRoot(): File = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    private companion object {
        const val PHOTO = "attachment_whistle_warning_photo"
        const val DOCUMENT = "attachment_whistle_warning_document"
        const val VOICE = "attachment_whistle_warning_voice"
        const val NOT_ACCEPTED = "attachment_error_not_accepted"
        const val UNOPENABLE = "attachment_state_unopenable_by_organisation"
        val KEYS = listOf(
            PHOTO,
            DOCUMENT,
            VOICE,
            NOT_ACCEPTED,
            UNOPENABLE,
            "attachment_whistle_warning_cancel",
            "attachment_whistle_warning_continue",
            "attachment_whistle_warning_send",
            "attachment_whistle_keep_name",
            "attachment_whistle_keep_name_supporting",
            "attachment_whistle_keep_name_state_on",
            "attachment_whistle_keep_name_state_off",
        )

        val LOCALES = listOf("de", "es", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")
    }
}
