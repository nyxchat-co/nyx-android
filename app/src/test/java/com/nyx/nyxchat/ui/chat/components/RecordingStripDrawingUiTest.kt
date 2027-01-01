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
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What of the recording strip depends on what is drawn: the phone's red dot, and where the cue stands for the size of its text. */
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
        settle()
        val window = (view.context as Activity).window
        val bitmap = Bitmap.createBitmap(window.decorView.width, window.decorView.height, Bitmap.Config.ARGB_8888)
        var copied: Int? = null
        PixelCopy.request(window, bitmap, { copied = it }, Handler(Looper.getMainLooper()))
        shadowOf(Looper.getMainLooper()).idle()
        check(copied == PixelCopy.SUCCESS) { "PixelCopy gave $copied" }
        val at = IntArray(2).also(view::getLocationInWindow)
        return bitmap.getPixel(at[0] + view.width / 2, at[1] + view.height / 2)
    }

    private companion object {
        /** Each settles three frames of 16ms: 30 of them are more than the loop's second. */
        const val FRAMES = 30
    }
}
