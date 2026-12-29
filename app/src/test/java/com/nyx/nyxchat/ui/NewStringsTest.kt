package com.nyx.nyxchat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The copy of the new-conversation sheet's whistle entry and of the encryption notice: written in
 * English as the design words it, and present in every language the app ships, each its own text.
 */
class NewStringsTest {

    @Test
    fun `should word the encryption notice as the design does`() {
        assertTrue(
            strings("values")[NOTICE] == "Messages are end-to-end encrypted. No one outside this chat, not even Nyx, can read them.",
        )
    }

    @Test
    fun `should carry every new string in every shipped language, none empty or left in English`() {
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
    fun `should word these strings exactly as the iOS app does`() {
        // The same text per key and language in Localizable.xcstrings, so both apps read alike.
        TEXTS.forEach { (directory, expected) ->
            val actual = strings(directory)
            expected.forEach { (key, text) ->
                assertEquals("$directory: $key", text, actual[key])
            }
        }
    }

    @Test
    fun `should drop the label of the Whistles FAB that no longer exists`() {
        (listOf("values") + LOCALES.map { "values-$it" }).forEach { directory ->
            assertFalse("$directory still has content_desc_new_whistle", strings(directory).containsKey("content_desc_new_whistle"))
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
            // aapt reads `\'` as the apostrophe it escapes
            .associate { it.getAttribute("name") to it.textContent.replace("\\'", "'") }
    }

    private companion object {
        const val NOTICE = "chat_encryption_notice"
        val KEYS = listOf(NOTICE, WHISTLE_TITLE, WHISTLE_SUBTITLE, "note_to_self_title", "new_chat_chooser_note_subtitle", "login_pin_first", "gcall_error_rate_limited", "gcall_error_busy", "gcall_microphone_off")
        const val WHISTLE_TITLE = "new_chat_chooser_whistle_title"
        const val WHISTLE_SUBTITLE = "new_chat_chooser_whistle_subtitle"
        val LOCALES = listOf("ar", "de", "es", "fa", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")

        val TEXTS = mapOf(
            "values" to mapOf(
                NOTICE to "Messages are end-to-end encrypted. No one outside this chat, not even Nyx, can read them.",
                WHISTLE_TITLE to "New whistle",
                WHISTLE_SUBTITLE to "Share information securely with an organisation",
            ),
            "values-de" to mapOf(
                NOTICE to "Nachrichten sind Ende-zu-Ende-verschlüsselt. Niemand außerhalb dieses Chats, nicht einmal Nyx, kann sie lesen.",
                WHISTLE_TITLE to "Neuer Hinweis",
                WHISTLE_SUBTITLE to "Teilen Sie Informationen sicher mit einer Organisation",
            ),
            "values-es" to mapOf(
                NOTICE to "Los mensajes están cifrados de extremo a extremo. Nadie fuera de este chat, ni siquiera Nyx, puede leerlos.",
                WHISTLE_TITLE to "Nuevo reporte",
                WHISTLE_SUBTITLE to "Comparte información de forma segura con una organización",
            ),
            "values-fr" to mapOf(
                NOTICE to "Les messages sont chiffrés de bout en bout. Personne en dehors de cette discussion, pas même Nyx, ne peut les lire.",
                WHISTLE_TITLE to "Nouveau signalement",
                WHISTLE_SUBTITLE to "Partagez des informations en toute sécurité avec une organisation",
            ),
            "values-it" to mapOf(
                NOTICE to "I messaggi sono cifrati end-to-end. Nessuno al di fuori di questa chat, nemmeno Nyx, può leggerli.",
                WHISTLE_TITLE to "Nuova segnalazione",
                WHISTLE_SUBTITLE to "Condividi informazioni in sicurezza con un'organizzazione",
            ),
            "values-ja" to mapOf(
                NOTICE to "メッセージはエンドツーエンドで暗号化されています。このチャットの外部の誰も、Nyx でさえも、内容を読むことはできません。",
                WHISTLE_TITLE to "新しい通報",
                WHISTLE_SUBTITLE to "組織と安全に情報を共有します",
            ),
            "values-ko" to mapOf(
                NOTICE to "메시지는 종단 간 암호화됩니다. 이 채팅 밖의 누구도, Nyx조차도 메시지를 읽을 수 없습니다.",
                WHISTLE_TITLE to "새 신고",
                WHISTLE_SUBTITLE to "조직과 안전하게 정보를 공유하세요",
            ),
            "values-pt" to mapOf(
                NOTICE to "As mensagens são criptografadas de ponta a ponta. Ninguém fora desta conversa, nem mesmo o Nyx, pode lê-las.",
                WHISTLE_TITLE to "Nova denúncia",
                WHISTLE_SUBTITLE to "Compartilhe informações com segurança com uma organização",
            ),
            "values-ru" to mapOf(
                NOTICE to "Сообщения защищены сквозным шифрованием. Никто за пределами этого чата, даже Nyx, не может их прочитать.",
                WHISTLE_TITLE to "Новое сообщение",
                WHISTLE_SUBTITLE to "Безопасно поделитесь информацией с организацией",
            ),
            "values-sr" to mapOf(
                NOTICE to "Poruke su end-to-end šifrovane. Niko izvan ovog ćaskanja, čak ni Nyx, ne može da ih pročita.",
                WHISTLE_TITLE to "Nova prijava",
                WHISTLE_SUBTITLE to "Bezbedno podelite informacije sa organizacijom",
            ),
            "values-zh" to mapOf(
                NOTICE to "消息采用端到端加密。此聊天之外的任何人，包括 Nyx，都无法读取这些消息。",
                WHISTLE_TITLE to "新建举报",
                WHISTLE_SUBTITLE to "与组织安全地分享信息",
            ),
        )
    }
}
