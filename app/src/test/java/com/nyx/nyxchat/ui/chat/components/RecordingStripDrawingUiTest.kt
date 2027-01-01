package com.nyx.nyxchat.ui.chat.components

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.PixelCopy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.MAX_LEVEL
import com.nyx.nyxchat.ui.chat.MessageInputSection
import com.nyx.nyxchat.ui.chat.VoiceCapture
import com.nyx.nyxchat.ui.chat.VoiceMeter
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What of the recording strip depends on what is drawn: the phone's red dot, the waveform, and where the cue stands for the size of its text. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w411dp-h100dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecordingStripDrawingUiTest {

    @Test
    fun `the dot pulses`() {
        val (drawn, red) = overOneLoop()

        assertTrue("solid at times", drawn.any { it == red })
        assertTrue("dim at times", drawn.any { it != red })
    }

    @Test
    fun `with the system's animations off the dot stands solid`() {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

        val (drawn, red) = overOneLoop()

        assertEquals(setOf(red), drawn.toSet())
    }

    @Test
    fun `the cue stands beside the waveform where it fits, and takes a line of its own where large text leaves no room`() {
        val table = listOf(Triple(320, 1f, false), Triple(208, 2f, true))

        table.forEach { (width, fontScale, ownLine) ->
            ComposeSemanticsHost {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                        // The window's own width is fixed, which the outer box keeps from the strip's
                        Box {
                            Box(Modifier.width(width.dp)) {
                                RecordingStrip(RecordingUi(elapsedMs = 12_000, levels = listOf(40), locked = false, slide = 0f, onDiscard = {}), Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }.use { host ->
                val time = host.nodeWithText("0:12").boundsInRoot
                val cue = host.nodeWithText("Slide to cancel").boundsInRoot

                assertEquals("$width dp at $fontScale", ownLine, cue.top >= time.bottom)
                if (!ownLine) assertTrue("room for the waveform", cue.left - time.right >= 36f)
            }
        }
    }

    @Test
    fun `the waveform in the composer follows the levels as they come`() {
        val meter = MutableStateFlow(VoiceMeter(12_000, List(60) { 1 }))
        ComposeSemanticsHost {
            MyApplicationTheme {
                MessageInputSection(
                    fieldState = TextFieldState(),
                    onImagesReceived = null,
                    onSendMessage = {},
                    onEditLast = {},
                    onScheduleClick = null,
                    canSendDraft = false,
                    characterLimit = null,
                    isOverLimit = false,
                    showTooLong = false,
                    onFooterHeightChange = {},
                    showsVoiceRecorder = true,
                    recorderStarted = true,
                    voiceCapture = VoiceCapture.LOCKED,
                    voiceMeter = meter,
                )
            }
        }.use { host ->
            val quiet = host.inkBesideTheTime()

            meter.value = VoiceMeter(12_000, List(60) { MAX_LEVEL })
            val loud = host.inkBesideTheTime()

            assertTrue("$loud pixels when loud, $quiet when quiet", loud > quiet * 2)
        }
    }

    /** How many pixels of the waveform's first 100dp are not the field's own colour. */
    private fun ComposeSemanticsHost.inkBesideTheTime(): Int {
        val drawn = drawn()
        val time = nodeWithText("0:12").boundsInRoot
        val at = IntArray(2).also(view::getLocationInWindow)
        val left = at[0] + time.right.toInt() + 8
        val top = at[1] + time.center.y.toInt() - 14
        val field = drawn.getPixel(left, top)
        return (left until left + 100).sumOf { x -> (top until top + 28).count { y -> drawn.getPixel(x, y) != field } }
    }

    /** The window as it is on the screen now. */
    private fun ComposeSemanticsHost.drawn(): Bitmap {
        settle()
        val window = (view.context as Activity).window
        val bitmap = Bitmap.createBitmap(window.decorView.width, window.decorView.height, Bitmap.Config.ARGB_8888)
        var copied: Int? = null
        PixelCopy.request(window, bitmap, { copied = it }, Handler(Looper.getMainLooper()))
        shadowOf(Looper.getMainLooper()).idle()
        check(copied == PixelCopy.SUCCESS) { "PixelCopy gave $copied" }
        return bitmap
    }

    /** The colour at the middle of the dot, frame after frame for longer than a loop, and the red it is drawn in. */
    private fun overOneLoop(): Pair<List<Int>, Int> {
        var red = 0
        return ComposeSemanticsHost {
            MyApplicationTheme {
                red = MaterialTheme.colorScheme.error.toArgb()
                PulsingRecordingDot()
            }
        }.use { host -> List(FRAMES) { host.middleOfTheDot() } to red }
    }

    private fun ComposeSemanticsHost.middleOfTheDot(): Int {
        val bitmap = drawn()
        val at = IntArray(2).also(view::getLocationInWindow)
        return bitmap.getPixel(at[0] + view.width / 2, at[1] + view.height / 2)
    }

    private companion object {
        /** Each settles three frames of 16ms: 30 of them are more than the loop's second. */
        const val FRAMES = 30
    }
}
