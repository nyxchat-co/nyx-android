package com.nyx.nyxchat.ui.chat.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.MediaSummary
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The export UI of a received item (`docs/protocols/attachments.md`, "On the device"): the menu lists only what the item
 * offers, each entry calling with its own action; the confirmation names the action, shows the
 * warning's lines and answers Cancel and Continue; and the tiles raise the menu, a file card on a
 * tap as well as on a long press, a picture and a voice note on a long press beside their own tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AttachmentExportUiTest {

    // The menu

    @Test
    fun `should list the offered actions, each calling with its own`() {
        val chosen = mutableListOf<ExportAction>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentExportSheetContent(
                    actions = listOf(ExportAction.OPEN_WITH, ExportAction.SHARE, ExportAction.SAVE),
                    onAction = { chosen += it },
                )
            }
        }.use { host ->
            host.click(host.nodeWithText("Open with…"))
            host.click(host.nodeWithText("Share…"))
            host.click(host.nodeWithText("Save to device"))

            assertEquals(listOf(ExportAction.OPEN_WITH, ExportAction.SHARE, ExportAction.SAVE), chosen)
        }
    }

    @Test
    fun `should leave out what the item does not offer`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentExportSheetContent(actions = listOf(ExportAction.SAVE), onAction = {})
            }
        }.use { host ->
            assertTrue(host.hasText("Save to device"))
            assertFalse(host.hasText("Open with…"))
            assertFalse(host.hasText("Share…"))
        }
    }

    // The confirmation

    @Test
    fun `should warn of the other app before a file is opened with it, and answer Cancel and Continue`() {
        val answers = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                ExportConfirmationContent(
                    action = ExportAction.OPEN_WITH,
                    warning = ExportWarning.OTHER_APP,
                    onConfirm = { answers += "continue" },
                    onDismiss = { answers += "cancel" },
                )
            }
        }.use { host ->
            assertTrue(host.hasText("Open in another app?"))
            assertTrue(host.hasText(OTHER_APP_LINE))
            assertFalse(host.hasText(OFFICE_LINE))

            host.click(host.nodeWithText("Cancel"))
            host.click(host.nodeWithText("Continue"))

            assertEquals(listOf("cancel", "continue"), answers)
        }
    }

    @Test
    fun `should add the office line for an office document, and name a share as one`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ExportConfirmationContent(
                    action = ExportAction.SHARE,
                    warning = ExportWarning.OFFICE_DOCUMENT,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }.use { host ->
            assertTrue(host.hasText("Share with another app?"))
            assertTrue(host.hasText(OTHER_APP_LINE))
            assertTrue(host.hasText(OFFICE_LINE))
        }
    }

    // The tiles

    @Test
    fun `a received file card raises its menu on a tap and on a long press`() {
        val actions = mutableListOf<AttachmentAction>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentItems(media = MediaSummary(listOf(FILE)), onBubble = Color.White, playback = null, onAction = { _, action -> actions += action })
            }
        }.use { host ->
            val card = host.nodeWithText("report.pdf")
            assertEquals("More options", card.config.getOrNull(SemanticsActions.OnClick)?.label)

            host.click(card)
            host.longClick(host.nodeWithText("report.pdf"))

            assertEquals(listOf(AttachmentAction.EXPORT, AttachmentAction.EXPORT), actions)
        }
    }

    @Test
    fun `a file card that offers no export takes no tap`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentItems(media = MediaSummary(listOf(FILE.copy(actions = emptySet()))), onBubble = Color.White, playback = null, onAction = { _, _ -> })
            }
        }.use { host ->
            val card = host.nodeWithText("report.pdf")
            assertFalse(card.config.contains(SemanticsActions.OnClick))
            assertFalse(card.config.contains(SemanticsActions.OnLongClick))
        }
    }

    @Test
    fun `a received photo opens the viewer on a tap and raises its menu on a long press`() {
        val actions = mutableListOf<AttachmentAction>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentItems(media = MediaSummary(listOf(PHOTO)), onBubble = Color.White, playback = null, onAction = { _, action -> actions += action })
            }
        }.use { host ->
            val frame = host.nodeWithClickLabel("Open photo")
            assertEquals("More options", frame.config.getOrNull(SemanticsActions.OnLongClick)?.label)

            host.click(frame)
            host.longClick(host.nodeWithClickLabel("Open photo"))

            assertEquals(listOf(AttachmentAction.OPEN, AttachmentAction.EXPORT), actions)
        }
    }

    @Test
    fun `a received voice note raises its menu on a long press of its track, and plays from its control`() {
        val actions = mutableListOf<AttachmentAction>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentItems(media = MediaSummary(listOf(VOICE)), onBubble = Color.White, playback = null, onAction = { _, action -> actions += action })
            }
        }.use { host ->
            host.longClick(host.nodes().single { it.config.getOrNull(SemanticsActions.OnLongClick)?.label == "More options" })
            host.click(host.nodeWithContentDescription("Play"))

            assertEquals(listOf(AttachmentAction.EXPORT, AttachmentAction.PLAY), actions)
        }
    }

    /** The one node whose click action is labelled [label]. */
    private fun ComposeSemanticsHost.nodeWithClickLabel(label: String): SemanticsNode = nodes().single { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }

    private companion object {
        const val OTHER_APP_LINE = "The other app may connect to the internet and reveal your IP address and when you opened this file."
        const val OFFICE_LINE = "Office documents often load content from the internet when they open."

        val FILE = AttachmentUi(
            id = "item-1",
            messageId = "message-1",
            kind = AttachmentKind.FILE,
            claimedKind = AttachmentKind.FILE,
            mediaType = "application/pdf",
            sniffedType = "application/pdf",
            shownMediaType = "application/pdf",
            typeMismatch = false,
            aspectRatio = null,
            durationMs = null,
            size = 184_000,
            name = "report.pdf",
            waveform = null,
            state = TransferState.AVAILABLE,
            progress = null,
            isOwn = false,
            previewRef = null,
            contentRef = null,
            actions = setOf(AttachmentAction.EXPORT),
            status = null,
        )

        val PHOTO = FILE.copy(
            kind = AttachmentKind.IMAGE,
            claimedKind = AttachmentKind.IMAGE,
            mediaType = "image/jpeg",
            sniffedType = "image/jpeg",
            shownMediaType = "image/jpeg",
            aspectRatio = 4f / 3f,
            name = null,
            actions = setOf(AttachmentAction.OPEN, AttachmentAction.EXPORT),
        )

        val VOICE = FILE.copy(
            kind = AttachmentKind.VOICE,
            claimedKind = AttachmentKind.VOICE,
            mediaType = "audio/mp4",
            sniffedType = "audio/mp4",
            shownMediaType = "audio/mp4",
            durationMs = 7_400,
            name = null,
            actions = setOf(AttachmentAction.PLAY, AttachmentAction.EXPORT),
        )
    }
}
