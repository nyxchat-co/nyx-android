package com.nyx.nyxchat.ui.chat.components

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.model.WhistleAttachmentWarning
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentOrigin
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.MediaSummary
import com.nyx.nyxchat.ui.chat.PendingAttachment
import com.nyx.nyxchat.ui.chat.PendingVoiceNote
import com.nyx.nyxchat.ui.chat.toAttachmentUi
import com.nyx.nyxchat.ui.stateDescription
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What a whistle source sees of attachments (`docs/protocols/attachments.md`): the photo
 * warning and a document's sheet with their buttons and the name choice, the attach sheet's entries
 * cut to what the thread receives, the selection strip with no "Send as file" and the voice warning,
 * an organisation's image that downloads on a tap and offers no export, the lines the gateway's
 * report gives a sent item, and the "not accepted" line of a failed send.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class WhistleAttachmentUiTest {

    // The warnings

    @Test
    fun `should show the photo warning with Cancel and Continue, each calling its own callback`() {
        val calls = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                WhistleAttachmentWarningContent(
                    warning = WhistleAttachmentWarning.PHOTO,
                    onConfirm = { calls += "continue" },
                    onDismiss = { calls += "cancel" },
                )
            }
        }.use { host ->
            assertTrue(host.hasText("A photo can identify your phone and where it was taken; screenshots show your screen size."))
            assertFalse(host.hasText("Keep the original name"))

            host.click(host.nodeWithText("Cancel"))
            host.advanceTimeBy(WHISTLE_CONFIRM_ARM_MS)
            host.click(host.nodeWithText("Continue"))

            assertEquals(listOf("cancel", "continue"), calls)
        }
    }

    @Test
    fun `should name the document, say what survives in it, and offer its name choice with Send`() {
        val calls = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                WhistleAttachmentWarningContent(
                    warning = WhistleAttachmentWarning.DOCUMENT,
                    onConfirm = { calls += "send" },
                    onDismiss = { calls += "cancel" },
                    documentName = "minutes.docx",
                    keepOriginalName = false,
                    onKeepOriginalNameChange = { calls += "keep=$it" },
                )
            }
        }.use { host ->
            assertTrue(host.hasText("minutes.docx"))
            assertTrue(
                host.hasText(
                    "What survives inside the file: author names, edit history and comments, embedded images with their EXIF, printer tracking dots, and the content itself.",
                ),
            )
            val toggle = host.nodeWithText("Keep the original name")
            assertEquals("Off", toggle.stateDescription)

            host.click(toggle)
            host.advanceTimeBy(WHISTLE_CONFIRM_ARM_MS)
            host.click(host.nodeWithText("Send"))
            host.click(host.nodeWithText("Cancel"))

            assertEquals(listOf("keep=true", "send", "cancel"), calls)
        }
    }

    @Test
    fun `should keep Continue off until the warning has been on screen a moment, and Cancel on`() {
        val calls = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                WhistleAttachmentWarningContent(
                    warning = WhistleAttachmentWarning.PHOTO,
                    onConfirm = { calls += "continue" },
                    onDismiss = { calls += "cancel" },
                )
            }
        }.use { host ->
            assertFalse(host.nodeWithText("Continue").canClick)
            host.advanceTimeBy(WHISTLE_CONFIRM_ARM_MS - 1)
            assertFalse(host.nodeWithText("Continue").canClick)
            host.click(host.nodeWithText("Cancel"))

            host.advanceTimeBy(1)
            host.click(host.nodeWithText("Continue"))

            assertEquals(listOf("cancel", "continue"), calls)
        }
    }

    @Test
    fun `should turn the confirm off again for the next warning, so a double tap confirms one`() {
        val calls = mutableListOf<String>()
        // The photo warning, then a document's sheet in the same place, as one Send raises them
        var stepsLeft by mutableStateOf(2)
        var keepName by mutableStateOf(false)
        ComposeSemanticsHost {
            MyApplicationTheme {
                WhistleAttachmentWarningContent(
                    warning = if (stepsLeft == 2) WhistleAttachmentWarning.PHOTO else WhistleAttachmentWarning.DOCUMENT,
                    onConfirm = {
                        calls += "confirm $stepsLeft"
                        stepsLeft--
                    },
                    onDismiss = {},
                    documentName = "minutes.docx",
                    keepOriginalName = keepName,
                    onKeepOriginalNameChange = { keepName = it },
                    stepKey = stepsLeft,
                )
            }
        }.use { host ->
            host.advanceTimeBy(WHISTLE_CONFIRM_ARM_MS)
            host.click(host.nodeWithText("Continue"))

            // The second tap lands on a sheet that has only just shown
            assertFalse(host.nodeWithText("Send").canClick)
            assertEquals(listOf("confirm 2"), calls)

            host.advanceTimeBy(WHISTLE_CONFIRM_ARM_MS)
            // Turning the name choice keeps Send on
            host.click(host.nodeWithText("Keep the original name"))
            assertTrue(host.nodeWithText("Send").canClick)
            host.click(host.nodeWithText("Send"))

            assertEquals(listOf("confirm 2", "confirm 1"), calls)
        }
    }

    @Test
    fun `should say the name choice is on when it is`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                WhistleAttachmentWarningContent(
                    warning = WhistleAttachmentWarning.DOCUMENT,
                    onConfirm = {},
                    onDismiss = {},
                    documentName = null,
                    keepOriginalName = true,
                )
            }
        }.use { host ->
            // A provider that names nothing leaves the sheet saying what it is
            assertTrue(host.hasText("File"))
            assertEquals("On", host.nodeWithText("Keep the original name").stateDescription)
        }
    }

    // The composer

    @Test
    fun `should leave out the attach sheet's entries the thread does not receive`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachSheetContent(onCameraClick = null, onPhotosClick = null, onFilesClick = {})
            }
        }.use { host ->
            assertFalse(host.hasText("Camera"))
            assertFalse(host.hasText("Photos"))
            assertTrue(host.hasText("Files"))
        }
    }

    @Test
    fun `should offer no send-as-file on a photo's chip where the strip offers none`() {
        val photo = PendingAttachment("content://media/picker/1", AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, displayName = "a.jpg", size = 10_000)
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentSelectionStrip(items = listOf(photo), onRemove = {}, onSendAsFileChange = { _, _ -> }, offersSendAsFile = false)
            }
        }.use { host ->
            assertFalse(host.nodeWithText("a.jpg").config.contains(SemanticsActions.OnClick))
            assertFalse(host.hasText("Send a.jpg as file"))
        }
    }

    @Test
    fun `should show the voice warning under a held voice note`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentSelectionStrip(
                    items = emptyList(),
                    onRemove = {},
                    onSendAsFileChange = { _, _ -> },
                    voiceNote = PendingVoiceNote(durationMs = 7_000),
                    offersSendAsFile = false,
                    warning = "Your voice can identify you",
                )
            }
        }.use { host ->
            assertTrue(host.hasText("Voice message 0:07"))
            assertTrue(host.hasText("Your voice can identify you"))
        }
    }

    // Organisation images

    @Test
    fun `should request the download when an organisation image's Download is tapped, and offer no export`() {
        val actions = mutableListOf<Pair<String, AttachmentAction>>()
        val image = received(TransferState.REMOTE)
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentItems(media = MediaSummary(listOf(image)), onBubble = Color.White, playback = null, onAction = { item, action -> actions += item.id to action })
            }
        }.use { host ->
            host.click(host.nodeWithContentDescription("Download"))

            assertEquals(listOf(ITEM to AttachmentAction.DOWNLOAD), actions)
            assertTrue(host.nodes().none { it.config.contains(SemanticsActions.OnLongClick) })
            assertFalse(host.hasText("More options"))
        }
    }

    @Test
    fun `should offer no long-press export on a downloaded organisation image`() {
        val actions = mutableListOf<AttachmentAction>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentItems(media = MediaSummary(listOf(received(TransferState.AVAILABLE))), onBubble = Color.White, playback = null, onAction = { _, action -> actions += action })
            }
        }.use { host ->
            // The decode itself runs in the isolated process, which a JVM test has none of; whatever
            // the picture comes to, nothing on the tile raises an export menu
            assertTrue(host.nodes().none { it.config.contains(SemanticsActions.OnLongClick) })
            assertFalse(host.hasText("More options"))
            assertTrue(AttachmentAction.EXPORT !in actions)
        }
    }

    // What the source sees

    @Test
    fun `should say on a sent item what the organisation's gateway reported`() {
        val lines = mapOf(
            PeerFetchState.REFUSED to "The organisation doesn't accept this file",
            PeerFetchState.EXPIRED to "Expired",
            PeerFetchState.CORRUPT to "Couldn't be opened by the organisation",
        )
        lines.forEach { (state, line) ->
            ComposeSemanticsHost {
                MyApplicationTheme {
                    AttachmentItems(media = MediaSummary(listOf(sentDocument(state))), onBubble = Color.White, playback = null, onAction = { _, _ -> })
                }
            }.use { host ->
                assertTrue("$state", host.hasText(line))
            }
        }
    }

    @Test
    fun `should say nothing on a sent item the organisation fetched`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentItems(media = MediaSummary(listOf(sentDocument(PeerFetchState.FETCHED))), onBubble = Color.White, playback = null, onAction = { _, _ -> })
            }
        }.use { host ->
            assertFalse(host.hasText("Received by the organisation"))
        }
    }

    @Test
    fun `should give a send the organisation does not accept its line`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                Text(sendFailureText(AttachmentSendFailure.NOT_ACCEPTED))
            }
        }.use { host ->
            assertTrue(host.hasText("The organisation doesn't accept this file"))
        }
    }

    private val SemanticsNode.canClick: Boolean
        get() = config.getOrNull(SemanticsActions.OnClick) != null

    private fun received(state: TransferState): AttachmentUi = Attachment(
        id = ITEM,
        index = 0,
        kind = AttachmentKind.IMAGE,
        mediaType = "image/jpeg",
        sniffedType = null,
        filename = null,
        size = 2_097_152,
        width = 2048,
        height = 1536,
        durationMs = null,
        transferState = state,
        transferredBytes = 0,
        peerFetchState = null,
    ).toAttachmentUi(MESSAGE, isOwn = false, messageStatus = MessageStatus.DELIVERED, canExport = false, isWhistle = true)

    private fun sentDocument(peerFetchState: PeerFetchState): AttachmentUi = Attachment(
        id = ITEM,
        index = 0,
        kind = AttachmentKind.FILE,
        mediaType = "application/pdf",
        sniffedType = null,
        filename = "document.pdf",
        size = 40_000,
        width = null,
        height = null,
        durationMs = null,
        transferState = TransferState.UPLOADED,
        transferredBytes = 40_000,
        peerFetchState = peerFetchState,
    ).toAttachmentUi(MESSAGE, isOwn = true, messageStatus = MessageStatus.DELIVERED, isWhistle = true)

    private companion object {
        const val MESSAGE = "message-1"
        const val ITEM = "item-1"
    }
}
