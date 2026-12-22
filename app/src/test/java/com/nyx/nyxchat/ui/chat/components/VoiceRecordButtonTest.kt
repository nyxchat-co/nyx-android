package com.nyx.nyxchat.ui.chat.components

import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.LayoutDirection
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.PendingVoiceNote
import com.nyx.nyxchat.ui.stateDescription
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The composer's hold-to-record mic (`docs/protocols/attachments.md`, "On the device"): the hold itself, from
 * touches dispatched to the composition (press, let go, slide to cancel, a gesture the platform
 * takes away, a second finger), and the mic kept out of the system's edge gestures; a screen
 * reader gets a toggle in place of the hold, with "Cancel recording" while it records; a slide
 * counts towards cancelling only towards the start edge, mirrored in a right-to-left layout; the
 * pending note's chip names its length and removes it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class VoiceRecordButtonTest {

    // The hold

    @Test
    fun `should press on touch and let go on lift`() = withMic { host, mic, at ->
        host.touch(touch(MotionEvent.ACTION_DOWN, at))
        assertEquals(1, mic.pressed)
        assertEquals(0, mic.released)

        host.touch(touch(MotionEvent.ACTION_UP, at, time = 400))

        assertEquals(1, mic.pressed)
        assertEquals(1, mic.released)
        assertEquals(0, mic.cancelled)
        assertEquals(0f, mic.slides.last())
    }

    @Test
    fun `should cancel instead of letting go once slid the whole way towards the start, and do nothing more on lift`() = withMic { host, mic, at ->
        val cancelDistancePx = Dimensions.composerVoiceCancelDistance.value * host.view.resources.displayMetrics.density

        host.touch(touch(MotionEvent.ACTION_DOWN, at))
        host.touch(touch(MotionEvent.ACTION_MOVE, at.copy(x = at.x - cancelDistancePx / 2), time = 100))
        assertEquals(0.5f, mic.slides.last(), 0.01f)
        host.touch(touch(MotionEvent.ACTION_MOVE, at.copy(x = at.x - cancelDistancePx - 1), time = 200))
        host.touch(touch(MotionEvent.ACTION_UP, at.copy(x = at.x - cancelDistancePx - 1), time = 300))

        assertEquals(1, mic.pressed)
        assertEquals(1, mic.cancelled)
        assertEquals(0, mic.released)
        assertEquals(0f, mic.slides.last())
    }

    @Test
    fun `should count a gesture the platform takes away as letting go`() = withMic { host, mic, at ->
        val cancelDistancePx = Dimensions.composerVoiceCancelDistance.value * host.view.resources.displayMetrics.density
        host.touch(touch(MotionEvent.ACTION_DOWN, at))
        host.touch(touch(MotionEvent.ACTION_MOVE, at.copy(x = at.x - cancelDistancePx / 2), time = 100))

        host.touch(touch(MotionEvent.ACTION_CANCEL, at.copy(x = at.x - cancelDistancePx / 2), time = 200))

        assertEquals(1, mic.released)
        assertEquals(0, mic.cancelled)
        assertEquals(0f, mic.slides.last())
    }

    @Test
    fun `should ignore a second finger`() = withMic { host, mic, at ->
        val other = at.copy(x = at.x - 4)
        host.touch(touch(MotionEvent.ACTION_DOWN, at))
        host.touch(touches(MotionEvent.ACTION_POINTER_DOWN, pointerIndex = 1, listOf(at, other), time = 100))

        // The first finger lifts, the second stays: that is letting go, and no new press
        host.touch(touches(MotionEvent.ACTION_POINTER_UP, pointerIndex = 0, listOf(at, other), time = 200))
        host.touch(touch(MotionEvent.ACTION_UP, other, time = 300, pointerId = 1))

        assertEquals(1, mic.pressed)
        assertEquals(1, mic.released)
        assertEquals(0, mic.cancelled)
    }

    @Test
    fun `should keep the mic out of the system's edge gestures, so a slide by the end edge does not go back`() = withMic { host, _, at ->
        val rects = host.view.systemGestureExclusionRects

        assertTrue("excluded: $rects", rects.any { it.contains(at.x.toInt(), at.y.toInt()) })
    }

    // Screen readers

    @Test
    fun `should start a locked recording from a screen reader's click, with no state while idle`() {
        var pressed = 0
        var released = 0
        var locked = 0
        ComposeSemanticsHost {
            MyApplicationTheme {
                VoiceRecordButton(recording = false, onPress = { pressed++ }, onRelease = { released++ }, onCancel = {}, onLock = { locked++ })
            }
        }.use { host ->
            val mic = host.nodeWithContentDescription("Record a voice message")

            assertNull(mic.stateDescription)
            assertNull(mic.config.getOrNull(SemanticsActions.CustomActions))
            host.click(mic)
            assertEquals(1, pressed)
            assertEquals(1, locked)
            assertEquals(0, released)
        }
    }

    @Test
    fun `should stop and keep from a screen reader's click while recording, and cancel through its action`() {
        var pressed = 0
        var released = 0
        var cancelled = 0
        ComposeSemanticsHost {
            MyApplicationTheme {
                VoiceRecordButton(recording = true, onPress = { pressed++ }, onRelease = { released++ }, onCancel = { cancelled++ })
            }
        }.use { host ->
            val mic = host.nodeWithContentDescription("Record a voice message")

            assertEquals("Recording", mic.stateDescription)
            assertEquals("Stop recording", mic.config.getOrNull(SemanticsActions.OnClick)?.label)
            host.click(mic)
            assertEquals(0, pressed)
            assertEquals(1, released)

            val cancel = mic.config.getOrNull(SemanticsActions.CustomActions).orEmpty().single()
            assertEquals("Cancel recording", cancel.label)
            assertTrue(cancel.action())
            assertEquals(1, cancelled)
        }
    }

    // The slide

    @Test
    fun `should count a slide towards the start edge only, mirrored in a right-to-left layout`() {
        // Left to right: leftwards is towards the start
        assertEquals(0.5f, slideToCancelProgress(dx = -50f, distancePx = 100f, layoutDirection = LayoutDirection.Ltr))
        assertEquals(1f, slideToCancelProgress(dx = -250f, distancePx = 100f, layoutDirection = LayoutDirection.Ltr))
        assertEquals(0f, slideToCancelProgress(dx = 80f, distancePx = 100f, layoutDirection = LayoutDirection.Ltr))

        // Right to left: rightwards is towards the start
        assertEquals(0.5f, slideToCancelProgress(dx = 50f, distancePx = 100f, layoutDirection = LayoutDirection.Rtl))
        assertEquals(0f, slideToCancelProgress(dx = -80f, distancePx = 100f, layoutDirection = LayoutDirection.Rtl))

        // No distance to slide
        assertEquals(0f, slideToCancelProgress(dx = -50f, distancePx = 0f, layoutDirection = LayoutDirection.Ltr))
    }

    @Test
    fun `should count the axis that has gone further as a share of its distance, up locking and the start edge cancelling`() {
        val ltr = LayoutDirection.Ltr
        val table = listOf(
            Triple(Pair(8f, -40f), VoiceSlide(cancel = 0f, lock = 0.5f), "up locks"),
            Triple(Pair(-48f, 8f), VoiceSlide(cancel = 0.5f, lock = 0f), "the start edge cancels"),
            Triple(Pair(-30f, -60f), VoiceSlide(cancel = 0f, lock = 0.75f), "a diagonal goes to the larger share, up"),
            Triple(Pair(-72f, -20f), VoiceSlide(cancel = 0.75f, lock = 0f), "a diagonal goes to the larger share, the edge"),
            Triple(Pair(-48f, -40f), VoiceSlide(cancel = 0.5f, lock = 0f), "a tie goes to the cancel"),
            Triple(Pair(60f, 50f), VoiceSlide(cancel = 0f, lock = 0f), "down and towards the end edge count as none"),
            Triple(Pair(8f, -400f), VoiceSlide(cancel = 0f, lock = 1f), "past the distance stops at one"),
        )

        table.forEach { (move, expected, why) -> assertEquals(why, expected, voiceSlideOf(move.first, move.second, cancelDistancePx = 96f, lockDistancePx = 80f, layoutDirection = ltr)) }
        assertEquals(VoiceSlide(0f, 0f), voiceSlideOf(8f, -40f, 96f, lockDistancePx = 0f, layoutDirection = ltr))
    }

    @Test
    fun `should show the time so far as m colon ss and the cue to slide to cancel while recording`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                VoiceRecordingIndicator(elapsedMs = 42_400)
            }
        }.use { host ->
            assertTrue(host.hasText("0:42"))
            assertTrue(host.hasText("Slide to cancel"))
        }
    }

    @Test
    fun `should show the pending voice note's chip with its length, and remove it`() {
        var removed = 0
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentSelectionStrip(
                    items = emptyList(),
                    onRemove = {},
                    onSendAsFileChange = { _, _ -> },
                    voiceNote = PendingVoiceNote(durationMs = 74_000),
                    onRemoveVoiceNote = { removed++ },
                )
            }
        }.use { host ->
            assertTrue(host.hasText("Voice message 1:14"))
            host.click(host.nodeWithContentDescription("Remove Voice message 1:14"))
            assertEquals(1, removed)
        }
    }

    @Test
    fun `should put the remove button ahead of the voice chip's glyph and label`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentSelectionStrip(
                    items = emptyList(),
                    onRemove = {},
                    onSendAsFileChange = { _, _ -> },
                    voiceNote = PendingVoiceNote(durationMs = 3_000),
                )
            }
        }.use { host ->
            val remove = host.nodeWithContentDescription("Remove Voice message 0:03").boundsInRoot
            val label = host.nodeWithText("Voice message 0:03").boundsInRoot
            assertTrue(remove.left < label.left)
        }
    }

    @Test
    fun `should give the chip and the warning each a surface, and no balloon around both`() {
        val shapes = mutableListOf<androidx.compose.ui.graphics.Shape>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentSelectionStrip(
                    items = emptyList(),
                    onRemove = {},
                    onSendAsFileChange = { _, _ -> },
                    voiceNote = PendingVoiceNote(durationMs = 3_000),
                    warning = "Your voice can identify you",
                    surface = { modifier, shape ->
                        shapes += shape
                        modifier
                    },
                )
            }
        }.use { host ->
            assertTrue(host.hasText("Voice message 0:03"))
            assertTrue(host.hasText("Your voice can identify you"))
            assertEquals("one for the chip, one for the warning", 2, shapes.distinct().size)
        }
    }

    /** What the mic reported. */
    private class Calls {
        var pressed = 0
        var released = 0
        var cancelled = 0
        val slides = mutableListOf<Float>()
    }

    /** An idle mic, its calls, and its centre in the composition's pixels. */
    private fun withMic(block: (ComposeSemanticsHost, Calls, Offset) -> Unit) {
        val calls = Calls()
        ComposeSemanticsHost {
            MyApplicationTheme {
                VoiceRecordButton(
                    recording = false,
                    onPress = { calls.pressed++ },
                    onRelease = { calls.released++ },
                    onCancel = { calls.cancelled++ },
                    onSlide = { calls.slides += it },
                )
            }
        }.use { host ->
            block(host, calls, host.nodeWithContentDescription("Record a voice message").boundsInRoot.center)
        }
    }

    /** One finger, [pointerId], at [at], [time] ms into the gesture. */
    private fun touch(action: Int, at: Offset, time: Long = 0, pointerId: Int = 0): MotionEvent = touches(action, pointerIndex = 0, listOf(at), time = time, firstId = pointerId)

    /** Fingers at [at], numbered from [firstId]; [pointerIndex] is the one [action] is about. */
    private fun touches(action: Int, pointerIndex: Int, at: List<Offset>, time: Long = 0, firstId: Int = 0): MotionEvent {
        val properties = Array(at.size) { index ->
            MotionEvent.PointerProperties().apply {
                id = firstId + index
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(at.size) { index ->
            MotionEvent.PointerCoords().apply {
                x = at[index].x
                y = at[index].y
                pressure = 1f
                size = 1f
            }
        }
        val masked = if (at.size > 1) action or (pointerIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
        return MotionEvent.obtain(0L, time, masked, at.size, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }
}
