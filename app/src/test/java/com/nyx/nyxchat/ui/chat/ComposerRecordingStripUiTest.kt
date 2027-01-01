package com.nyx.nyxchat.ui.chat

import android.content.ClipDescription
import android.net.Uri
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.stateDescription
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The strip that stands in the composer's field while a voice note records (`docs/protocols/attachments.md`, "On the device"): what it
 * shows while the mic is held and once the recording is locked, and what the field under it still does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w411dp-h891dp-mdpi")
class ComposerRecordingStripUiTest {

    @Test
    fun `a press shorter than a long press leaves the field as it was`() = composer { host ->
        recording(VoiceCapture.HELD)
        host.settle()

        assertFalse(host.hasText("0:12"))
        assertFalse(field(host).isHidden)

        host.pastTheHold()
        assertTrue(host.hasText("0:12"))
    }

    @Test
    fun `while the mic is held the strip has the time and the cue, and no bin`() = composer { host ->
        recording(VoiceCapture.HELD)
        host.pastTheHold()

        assertTrue(host.hasText("0:12"))
        assertTrue(host.hasText("Slide to cancel"))
        assertNull(host.nodeWithText("0:12").stateDescription)
        assertNull(described(host, "Cancel recording"))
        assertNull(described(host, "Attach a photo or file"))
        assertTrue(field(host).isHidden)
    }

    @Test
    fun `once locked the bin takes the cue's place, Send the mic's, and the time says it is locked`() = composer { host ->
        recording(VoiceCapture.LOCKED)
        host.settle()

        assertFalse(host.hasText("Slide to cancel"))
        assertFalse(host.hasText("Cancel"))
        assertEquals("Recording locked", host.nodeWithText("0:12").stateDescription)

        val bin = host.nodeWithContentDescription("Cancel recording")
        assertEquals(48f, bin.boundsInRoot.width, 0.5f)
        assertEquals(48f, bin.boundsInRoot.height, 0.5f)
        assertTrue("the bin stands before the time", bin.boundsInRoot.right <= host.nodeWithText("0:12").boundsInRoot.left)
        host.click(bin)
        assertEquals(1, cancelled)

        host.click(host.nodeWithContentDescription("Send voice message"))
        assertEquals(1, sent)
    }

    @Test
    fun `the field is back when the recording ends`() = composer { host ->
        recording(VoiceCapture.LOCKED)
        host.settle()

        ended()
        host.settle()

        assertFalse(host.hasText("0:12"))
        assertFalse(field(host).isHidden)
        assertTrue(described(host, "Attach a photo or file") != null)
    }

    @Test
    fun `the field keeps the keyboard under the strip, and takes nothing typed until it ends`() = composer(focus = true) { host ->
        assertTrue(field(host).isFocused)

        recording(VoiceCapture.HELD)
        host.pastTheHold()
        assertTrue(field(host).isFocused)
        capture = VoiceCapture.LOCKED
        host.settle()

        assertTrue(field(host).isFocused)
        keyboard(host).commitText("a", 1)
        host.settle()
        assertEquals("", text.text.toString())

        ended()
        host.settle()
        keyboard(host).commitText("b", 1)
        host.settle()
        assertEquals("b", text.text.toString())
    }

    @Test
    fun `an image the keyboard hands over while recording is not attached`() = composer(focus = true) { host ->
        recording(VoiceCapture.LOCKED)
        host.settle()

        keyboard(host).commitImage()
        host.settle()
        assertEquals(0, images)

        ended()
        host.settle()
        keyboard(host).commitImage()
        host.settle()
        assertEquals(1, images)
    }

    @Test
    fun `a touch on the strip does not reach the field under it`() = composer { host ->
        recording(VoiceCapture.LOCKED)
        host.settle()
        val middle: Offset = field(host).boundsInRoot.center

        host.touch(touch(MotionEvent.ACTION_DOWN, middle, time = 0))
        host.touch(touch(MotionEvent.ACTION_UP, middle, time = 50))

        assertFalse(field(host).isFocused)
    }

    /** What the screen holds of a recording, and what the composer reported. */
    private class Composer {
        val text = TextFieldState()
        var started by mutableStateOf(false)
        val meter = MutableStateFlow(VoiceMeter(12_000, listOf(20, 200)))
        var capture by mutableStateOf(VoiceCapture.IDLE)
        var cancelled = 0
        var sent = 0
        var images = 0

        fun recording(held: VoiceCapture) {
            started = true
            capture = held
        }

        fun ended() {
            started = false
            capture = VoiceCapture.IDLE
        }
    }

    private fun composer(focus: Boolean = false, block: Composer.(ComposeSemanticsHost) -> Unit) {
        val composer = Composer()
        ComposeSemanticsHost {
            MyApplicationTheme {
                MessageInputSection(
                    fieldState = composer.text,
                    onImagesReceived = { composer.images++ },
                    onSendMessage = {},
                    onEditLast = {},
                    onScheduleClick = null,
                    canSendDraft = false,
                    characterLimit = null,
                    isOverLimit = false,
                    showTooLong = false,
                    onFooterHeightChange = {},
                    attachAvailability = AttachmentSendAvailability.Available,
                    showsVoiceRecorder = true,
                    recorderStarted = composer.started,
                    voiceCapture = composer.capture,
                    voiceMeter = composer.meter,
                    onVoiceCancel = { composer.cancelled++ },
                    onVoiceSend = { composer.sent++ },
                    focusRequest = if (focus) 1 else 0,
                )
            }
        }.use { host -> composer.block(host) }
    }

    /** The press starts the wait for a long press, which then passes. */
    private fun ComposeSemanticsHost.pastTheHold() {
        settle()
        advanceTimeBy(HOLD_MS)
    }

    private fun field(host: ComposeSemanticsHost): SemanticsNode = host.nodes().single { it.config.getOrNull(SemanticsProperties.EditableText) != null }

    private val SemanticsNode.isHidden: Boolean
        get() = config.contains(SemanticsProperties.HideFromAccessibility)

    private val SemanticsNode.isFocused: Boolean
        get() = config.getOrNull(SemanticsProperties.Focused) == true

    private fun described(host: ComposeSemanticsHost, description: String): SemanticsNode? = host.nodes().firstOrNull { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true
    }

    /** The connection the keyboard types through. */
    private fun keyboard(host: ComposeSemanticsHost): InputConnection = checkNotNull(host.view.onCreateInputConnection(EditorInfo())) { "no field takes the keyboard" }

    private fun InputConnection.commitImage() {
        commitContent(InputContentInfo(Uri.parse("content://keyboard/1.png"), ClipDescription("image", arrayOf("image/png"))), 0, null)
    }

    private fun touch(action: Int, at: Offset, time: Long): MotionEvent = MotionEvent.obtain(0L, time, action, at.x, at.y, 0)

    private companion object {
        /** Past the long press after which a held mic shows the recording. */
        const val HOLD_MS = 1_000L
    }
}
