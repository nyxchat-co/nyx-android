package com.nyx.nyxchat.data.attachments.export

import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * [ExportPolicy], row by row of the `docs/protocols/attachments.md`, "On the device" table, for direct, group and whistle
 * conversations: what "Save to device", "Open with" and "Share" are offered for, the confirmation
 * a file asks for, the refusal of bytes that differ from their claim, and every type that never
 * goes to another app.
 */
class ExportPolicyTest {

    // direct and group

    @Test
    fun `should offer save and share, with no confirmation, for images and voice in direct and group conversations`() {
        val media = listOf(
            Triple(AttachmentKind.IMAGE, "image/jpeg", SniffedType.JPEG),
            Triple(AttachmentKind.IMAGE, "image/png", SniffedType.PNG),
            Triple(AttachmentKind.VOICE, "audio/mp4", SniffedType.M4A),
            Triple(AttachmentKind.VOICE, "audio/mp4", SniffedType.MP4),
        )
        PEER_CONVERSATIONS.forEach { conversation ->
            media.forEach { (kind, claimed, sniffed) ->
                assertEquals(
                    "$conversation $kind $claimed $sniffed",
                    ExportOptions(setOf(ExportAction.SAVE, ExportAction.SHARE), ExportWarning.NONE),
                    decide(kind, claimed, sniffed, conversation = conversation),
                )
            }
        }
    }

    @Test
    fun `should offer a video to the default player, with no confirmation, beside save and share`() {
        PEER_CONVERSATIONS.forEach { conversation ->
            assertEquals(
                "$conversation",
                ExportOptions(ALL, ExportWarning.NONE),
                decide(AttachmentKind.VIDEO, "video/mp4", SniffedType.MP4, conversation = conversation),
            )
        }
    }

    @Test
    fun `should offer a video to no other app before its bytes were sniffed, or when they are not the MP4 it claims`() {
        PEER_CONVERSATIONS.forEach { conversation ->
            assertEquals(SAVE_ONLY, decide(AttachmentKind.VIDEO, "video/mp4", sniffed = null, conversation = conversation))
            listOf(SniffedType.QUICKTIME, SniffedType.HTML, SniffedType.UNKNOWN, SniffedType.JPEG).forEach { sniffed ->
                assertEquals("$conversation $sniffed", SAVE_ONLY, decide(AttachmentKind.VIDEO, "video/mp4", sniffed, conversation = conversation))
            }
        }
    }

    @Test
    fun `should not offer a picture or a voice note to another app as a viewer, only as a share`() {
        PEER_CONVERSATIONS.forEach { conversation ->
            listOf(
                Triple(AttachmentKind.IMAGE, "image/jpeg", SniffedType.JPEG),
                Triple(AttachmentKind.VOICE, "audio/mp4", SniffedType.M4A),
            ).forEach { (kind, claimed, sniffed) ->
                assertFalse("$conversation $kind", ExportAction.OPEN_WITH in decide(kind, claimed, sniffed, conversation = conversation).actions)
            }
        }
    }

    @Test
    fun `should offer save, open with and share for a PDF or plain text, with the other-app confirmation`() {
        PEER_CONVERSATIONS.forEach { conversation ->
            listOf("application/pdf" to SniffedType.PDF, "text/plain" to SniffedType.TEXT).forEach { (claimed, sniffed) ->
                assertEquals(
                    "$conversation $claimed",
                    ExportOptions(ALL, ExportWarning.OTHER_APP),
                    decide(AttachmentKind.FILE, claimed, sniffed, filename = "notes", conversation = conversation),
                )
            }
        }
    }

    @Test
    fun `should offer save, open with and share for OOXML and ODF documents, with the office line added`() {
        val documents = listOf(
            DOCX to SniffedType.DOCX,
            DOCX to SniffedType.OOXML,
            XLSX to SniffedType.XLSX,
            XLSX to SniffedType.OOXML,
            PPTX to SniffedType.PPTX,
            PPTX to SniffedType.OOXML,
            "application/vnd.oasis.opendocument.text" to SniffedType.ODT,
            "application/vnd.oasis.opendocument.spreadsheet" to SniffedType.ODS,
            "application/vnd.oasis.opendocument.presentation" to SniffedType.ODP,
            "application/vnd.oasis.opendocument.graphics" to SniffedType.ODG,
        )
        PEER_CONVERSATIONS.forEach { conversation ->
            documents.forEach { (claimed, sniffed) ->
                assertEquals(
                    "$conversation $claimed $sniffed",
                    ExportOptions(ALL, ExportWarning.OFFICE_DOCUMENT),
                    decide(AttachmentKind.FILE, claimed, sniffed, filename = "Quarterly report.docx", conversation = conversation),
                )
            }
        }
    }

    @Test
    fun `should offer only save for a file whose type is not on the open-with list`() {
        val files = listOf(
            "image/jpeg" to SniffedType.JPEG,
            "image/gif" to SniffedType.GIF,
            "video/quicktime" to SniffedType.QUICKTIME,
            "application/octet-stream" to SniffedType.UNKNOWN,
            "application/vnd.ms-word.document.macroEnabled.12" to SniffedType.DOCX,
            "application/vnd.openxmlformats-officedocument.wordprocessingml.template" to SniffedType.DOCX,
        )
        PEER_CONVERSATIONS.forEach { conversation ->
            files.forEach { (claimed, sniffed) ->
                assertEquals("$conversation $claimed", SAVE_ONLY, decide(AttachmentKind.FILE, claimed, sniffed, conversation = conversation))
            }
        }
    }

    // whistle

    @Test
    fun `should offer nothing at all in a whistle thread`() {
        val items = listOf(
            Triple(AttachmentKind.IMAGE, "image/jpeg", SniffedType.JPEG),
            Triple(AttachmentKind.VIDEO, "video/mp4", SniffedType.MP4),
            Triple(AttachmentKind.VOICE, "audio/mp4", SniffedType.M4A),
            Triple(AttachmentKind.FILE, "application/pdf", SniffedType.PDF),
            Triple(AttachmentKind.FILE, "text/plain", SniffedType.TEXT),
            Triple(AttachmentKind.FILE, DOCX, SniffedType.DOCX),
            Triple(AttachmentKind.FILE, "application/zip", SniffedType.ZIP),
        )
        items.forEach { (kind, claimed, sniffed) ->
            assertEquals("$kind $claimed", ExportOptions.NONE, decide(kind, claimed, sniffed, conversation = ConversationType.WHISTLE))
        }
    }

    @Test
    fun `should offer nothing for an organisation image, downloaded at its one padded size, nor for a file the source sent`() {
        // An organisation's image: a JPEG of padded_size 2 097 152, verified on this device.
        // The policy reads no size: the thread alone refuses it, whatever the item is.
        assertEquals(
            ExportOptions.NONE,
            decide(AttachmentKind.IMAGE, "image/jpeg", SniffedType.JPEG, conversation = ConversationType.WHISTLE, state = TransferState.AVAILABLE),
        )

        // A file the source sent there: its own item is never AVAILABLE, in any state it can be in
        listOf(TransferState.PREPARING, TransferState.ENCRYPTED, TransferState.UPLOADING, TransferState.UPLOADED, TransferState.FAILED).forEach { state ->
            assertEquals(
                "$state",
                ExportOptions.NONE,
                decide(AttachmentKind.FILE, "application/pdf", SniffedType.PDF, filename = "document.pdf", conversation = ConversationType.WHISTLE, state = state),
            )
        }
    }

    // the item's state

    @Test
    fun `should offer an item this device sent from its encryption on what a received one offers, a file included`() {
        PEER_CONVERSATIONS.forEach { conversation ->
            SENT_STATES.forEach { state ->
                assertEquals(
                    "$conversation $state",
                    ExportOptions(ALL, ExportWarning.OTHER_APP),
                    decide(AttachmentKind.FILE, "application/pdf", SniffedType.PDF, conversation = conversation, state = state),
                )
                assertEquals(
                    "$conversation $state",
                    ExportOptions(ALL, ExportWarning.NONE),
                    decide(AttachmentKind.VIDEO, "video/mp4", SniffedType.MP4, conversation = conversation, state = state),
                )
                // A sent file of any other type can still be downloaded, which is the one thing it offers
                assertEquals("$conversation $state", SAVE_ONLY, decide(AttachmentKind.FILE, "application/zip", SniffedType.ZIP, filename = "photos.zip", conversation = conversation, state = state))
                assertEquals("$conversation $state", SAVE_ONLY, decide(AttachmentKind.FILE, "application/octet-stream", sniffed = null, conversation = conversation, state = state))
            }
        }
    }

    @Test
    fun `should offer nothing for an item that is neither here nor one this device has encrypted whole`() {
        TransferState.entries.filter { it != TransferState.AVAILABLE && it !in SENT_STATES }.forEach { state ->
            PEER_CONVERSATIONS.forEach { conversation ->
                assertEquals("$conversation $state", ExportOptions.NONE, decide(AttachmentKind.FILE, "application/pdf", SniffedType.PDF, conversation = conversation, state = state))
                assertEquals("$conversation $state", ExportOptions.NONE, decide(AttachmentKind.IMAGE, "image/jpeg", SniffedType.JPEG, conversation = conversation, state = state))
            }
        }
    }

    // view once

    @Test
    fun `should offer nothing at all for a view-once item, in any kind, state or conversation`() {
        val items = listOf(
            Triple(AttachmentKind.IMAGE, "image/jpeg", SniffedType.JPEG),
            Triple(AttachmentKind.VIDEO, "video/mp4", SniffedType.MP4),
            Triple(AttachmentKind.VOICE, "audio/mp4", SniffedType.M4A),
            Triple(AttachmentKind.FILE, "application/pdf", SniffedType.PDF),
        )
        ConversationType.entries.forEach { conversation ->
            (SENT_STATES + TransferState.AVAILABLE).forEach { state ->
                items.forEach { (kind, claimed, sniffed) ->
                    assertEquals(
                        "$conversation $state $kind",
                        ExportOptions.NONE,
                        decide(kind, claimed, sniffed, conversation = conversation, state = state, viewOnce = true),
                    )
                }
            }
        }
    }

    // bytes against the claim

    @Test
    fun `should hand nothing to another app whose sniffed type differs from the claimed one`() {
        val mismatches = listOf(
            Triple(AttachmentKind.FILE, "application/pdf", SniffedType.TEXT),
            Triple(AttachmentKind.FILE, "application/pdf", SniffedType.UNKNOWN),
            Triple(AttachmentKind.FILE, "application/pdf", SniffedType.ZIP),
            Triple(AttachmentKind.FILE, "text/plain", SniffedType.HTML),
            Triple(AttachmentKind.FILE, "text/plain", SniffedType.SVG),
            Triple(AttachmentKind.FILE, "text/plain", SniffedType.UNKNOWN),
            Triple(AttachmentKind.FILE, DOCX, SniffedType.XLSX),
            Triple(AttachmentKind.FILE, DOCX, SniffedType.APK),
            Triple(AttachmentKind.FILE, DOCX, SniffedType.JAR),
            Triple(AttachmentKind.FILE, DOCX, SniffedType.ZIP),
            Triple(AttachmentKind.FILE, "application/vnd.oasis.opendocument.text", SniffedType.ODS),
            Triple(AttachmentKind.FILE, "application/vnd.oasis.opendocument.text", SniffedType.EPUB),
            Triple(AttachmentKind.IMAGE, "image/jpeg", SniffedType.PNG),
            Triple(AttachmentKind.IMAGE, "image/jpeg", SniffedType.WEBP),
            Triple(AttachmentKind.IMAGE, "image/png", SniffedType.SVG),
            Triple(AttachmentKind.VIDEO, "video/mp4", SniffedType.QUICKTIME),
            Triple(AttachmentKind.VIDEO, "video/mp4", SniffedType.HTML),
            Triple(AttachmentKind.VOICE, "audio/mp4", SniffedType.UNKNOWN),
        )
        PEER_CONVERSATIONS.forEach { conversation ->
            mismatches.forEach { (kind, claimed, sniffed) ->
                assertEquals("$conversation $kind $claimed $sniffed", SAVE_ONLY, decide(kind, claimed, sniffed, conversation = conversation))
            }
        }
    }

    @Test
    fun `should hand nothing to another app before the bytes were sniffed`() {
        PEER_CONVERSATIONS.forEach { conversation ->
            assertEquals(SAVE_ONLY, decide(AttachmentKind.FILE, "application/pdf", sniffed = null, conversation = conversation))
            assertEquals(SAVE_ONLY, decide(AttachmentKind.IMAGE, "image/jpeg", sniffed = null, conversation = conversation))
        }
    }

    // what never goes to another app

    @Test
    fun `should never open or share an app, markup, script, contact card, calendar or archive, even when the bytes agree`() {
        val forbidden = listOf(
            "application/vnd.android.package-archive" to SniffedType.APK,
            "text/html" to SniffedType.HTML,
            "application/xhtml+xml" to SniffedType.XML,
            "image/svg+xml" to SniffedType.SVG,
            "application/xml" to SniffedType.XML,
            "text/xml" to SniffedType.XML,
            "text/javascript" to SniffedType.TEXT,
            "application/javascript" to SniffedType.TEXT,
            "text/vcard" to SniffedType.TEXT,
            "text/x-vcard" to SniffedType.TEXT,
            "text/calendar" to SniffedType.TEXT,
            "application/zip" to SniffedType.ZIP,
            "application/java-archive" to SniffedType.JAR,
            "application/epub+zip" to SniffedType.EPUB,
            "application/x-7z-compressed" to SniffedType.UNKNOWN,
            "application/vnd.rar" to SniffedType.UNKNOWN,
            "application/gzip" to SniffedType.UNKNOWN,
            "application/x-tar" to SniffedType.UNKNOWN,
        )
        PEER_CONVERSATIONS.forEach { conversation ->
            forbidden.forEach { (claimed, sniffed) ->
                assertEquals("$conversation $claimed", SAVE_ONLY, decide(AttachmentKind.FILE, claimed, sniffed, conversation = conversation))
            }
        }
    }

    @Test
    fun `should never open or share a file named as an app, markup, script, contact card, calendar or archive`() {
        val names = listOf(
            "invoice.pdf.apk", "page.html", "page.HTM", "page.xhtml", "logo.svg", "feed.xml", "run.js", "run.mjs",
            "contact.vcf", "meeting.ics", "bundle.zip", "lib.jar", "photos.7z", "photos.rar", "backup.tar.gz", "book.epub",
        )
        PEER_CONVERSATIONS.forEach { conversation ->
            names.forEach { name ->
                assertEquals("$conversation $name", SAVE_ONLY, decide(AttachmentKind.FILE, "application/pdf", SniffedType.PDF, filename = name, conversation = conversation))
            }
        }
    }

    @Test
    fun `should offer open with for a file whose name has no extension or one on the list`() {
        listOf(null, "notes", "Notes.PDF", "report.final.pdf", ".hidden", "trailing.").forEach { name ->
            assertEquals("$name", ExportOptions(ALL, ExportWarning.OTHER_APP), decide(AttachmentKind.FILE, "application/pdf", SniffedType.PDF, filename = name))
        }
    }

    private fun decide(
        kind: AttachmentKind,
        claimed: String,
        sniffed: SniffedType?,
        filename: String? = null,
        conversation: ConversationType = ConversationType.DIRECT,
        state: TransferState = TransferState.AVAILABLE,
        viewOnce: Boolean = false,
    ): ExportOptions = ExportPolicy.decide(kind, claimed, sniffed, filename, conversation, state, viewOnce)

    private companion object {
        val PEER_CONVERSATIONS = listOf(ConversationType.DIRECT, ConversationType.GROUP)
        val ALL = setOf(ExportAction.SAVE, ExportAction.OPEN_WITH, ExportAction.SHARE)
        val SAVE_ONLY = ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE)

        /** The states of an item this device sent whose file holds the whole object: encrypted, on its way and sent. */
        val SENT_STATES = listOf(TransferState.ENCRYPTED, TransferState.UPLOADING, TransferState.UPLOADED)

        const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        const val PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    }
}
