package com.nyx.nyxchat.ui.chat.components

import android.text.format.Formatter
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.AttachmentOrigin
import com.nyx.nyxchat.ui.chat.PendingAttachment
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The attach sheet's three entries (`docs/protocols/attachments.md`, "On the device") and the selection strip above the
 * composer: each entry calls its own callback; each chip names its item by file name and size, and
 * its remove button removes that item alone; "Send as file" is a row per picked photo, opened from
 * that photo's chip and offered for no camera photo or file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AttachSheetTest {

    @Test
    fun `should offer the camera, the photos and the files, each calling its own callback`() {
        val calls = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachSheetContent(
                    onCameraClick = { calls += "camera" },
                    onPhotosClick = { calls += "photos" },
                    onFilesClick = { calls += "files" },
                )
            }
        }.use { host ->
            host.click(host.nodeWithText("Camera"))
            host.click(host.nodeWithText("Photos"))
            host.click(host.nodeWithText("Files"))

            assertEquals(listOf("camera", "photos", "files"), calls)
        }
    }

    @Test
    fun `should name each chip by its file and size, and remove the tapped chip's own item`() {
        // Three chips: as many as the strip lays out in the test window before it scrolls
        val removed = mutableListOf<PendingAttachment>()
        val items = listOf(
            PendingAttachment("content://media/picker/1", AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, displayName = "IMG_0001.jpg", size = 1_200_000),
            PendingAttachment("content://docs/1", AttachmentKind.FILE, AttachmentOrigin.DOCUMENT, displayName = "contract_v1.pdf", size = 184_000),
            PendingAttachment("content://docs/2", AttachmentKind.FILE, AttachmentOrigin.DOCUMENT, displayName = "contract_v2.pdf", size = 191_000),
        )
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentSelectionStrip(items = items, onRemove = { removed += it }, onSendAsFileChange = { _, _ -> })
            }
        }.use { host ->
            // A pick carries its file name and size
            assertTrue(host.hasText("IMG_0001.jpg"))
            assertTrue(host.hasText("contract_v1.pdf"))
            assertTrue(host.hasText("contract_v2.pdf"))
            assertTrue(host.hasText(Formatter.formatShortFileSize(RuntimeEnvironment.getApplication(), 191_000)))
            // The chip's glyph says what a named pick is, since its label no longer does
            assertTrue("Photo" in host.nodeWithText("IMG_0001.jpg").contentDescriptions)

            // Each remove button names its own item, so two contracts read apart
            host.click(host.nodeWithContentDescription("Remove contract_v2.pdf"))
            assertEquals(listOf(items[2]), removed)
            host.click(host.nodeWithContentDescription("Remove IMG_0001.jpg"))
            assertEquals(listOf(items[2], items[0]), removed)
        }
    }

    @Test
    fun `should open send-as-file for the tapped photo alone and toggle that photo`() {
        val changes = mutableListOf<Pair<PendingAttachment, Boolean>>()
        val first = PendingAttachment("content://media/picker/1", AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, displayName = "a.jpg", size = 10_000)
        val second = PendingAttachment("content://media/picker/2", AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, displayName = "b.jpg", size = 20_000)
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentSelectionStrip(items = listOf(first, second), onRemove = {}, onSendAsFileChange = { item, on -> changes += item to on })
            }
        }.use { host ->
            // Nothing is open until a photo's chip is tapped
            assertFalse(host.hasText("Send a.jpg as file"))
            assertFalse(host.hasText("Send b.jpg as file"))

            host.click(host.nodeWithText("a.jpg"))
            assertTrue(host.hasText("Send a.jpg as file"))
            assertFalse(host.hasText("Send b.jpg as file"))
            assertTrue(host.hasText("Sends the original without resizing it. Anything stored inside it, such as the location, stays."))

            host.click(host.nodeWithText("Send a.jpg as file"))
            assertEquals(listOf(first to true), changes)

            // Tapping the other photo moves the row to it; tapping the open one again closes it
            host.click(host.nodeWithText("b.jpg"))
            assertFalse(host.hasText("Send a.jpg as file"))
            assertTrue(host.hasText("Send b.jpg as file"))
            host.click(host.nodeWithText("b.jpg"))
            assertFalse(host.hasText("Send b.jpg as file"))
        }
    }

    @Test
    fun `should show a photo sent as a file with a file's glyph, and its switch on`() {
        val photo = PendingAttachment("content://media/picker/1", AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, displayName = "a.jpg", size = 10_000, sendAsFile = true)
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentSelectionStrip(items = listOf(photo), onRemove = {}, onSendAsFileChange = { _, _ -> })
            }
        }.use { host ->
            val chip = host.nodeWithText("a.jpg")
            assertTrue("File" in chip.contentDescriptions)

            host.click(chip)
            assertEquals("On", host.nodeWithText("Send a.jpg as file").config.getOrNull(SemanticsProperties.StateDescription))
        }
    }

    @Test
    fun `should offer no send-as-file for a camera photo, an animated picture or a file`() {
        val items = listOf(
            PendingAttachment("nyx-capture://1", AttachmentKind.IMAGE, AttachmentOrigin.CAMERA),
            PendingAttachment("content://media/picker/1", AttachmentKind.FILE, AttachmentOrigin.PHOTO_PICKER, displayName = "dance.gif", size = 640_000),
            PendingAttachment("content://docs/1", AttachmentKind.FILE, AttachmentOrigin.DOCUMENT, displayName = "contract.pdf", size = 184_000),
        )
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentSelectionStrip(items = items, onRemove = {}, onSendAsFileChange = { _, _ -> })
            }
        }.use { host ->
            // A camera frame has no name, so its chip and its remove button say what it is
            assertTrue(host.hasText("Camera photo"))
            host.nodeWithContentDescription("Remove Camera photo")

            // None of the chips takes a tap: their labels are plain text, not a button's
            for (label in listOf("Camera photo", "dance.gif", "contract.pdf")) {
                assertFalse(label, host.nodeWithText(label).config.contains(SemanticsActions.OnClick))
            }
            assertFalse(host.hasText("Send Camera photo as file"))
            assertFalse(host.hasText("Send dance.gif as file"))
            assertFalse(host.hasText("Send contract.pdf as file"))
        }
    }

    /** The content descriptions merged into this node, a chip's glyph among them. */
    private val SemanticsNode.contentDescriptions: List<String>
        get() = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
}
