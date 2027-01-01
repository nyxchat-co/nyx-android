package com.nyx.nyxchat.ui.setup

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.use
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class PinBoxesTest {

    @Test
    fun `the caret asks for a frame only when it appears or goes`() = assertEquals(10, framesIn(MILLIS_OF_TEN_BLINKS, windowFocused = true))

    @Test
    fun `the caret of a window in the background asks for none`() = assertEquals(0, framesIn(MILLIS_OF_TEN_BLINKS, windowFocused = false))

    /** The frames that a window draws for the boxes once they stand. */
    private fun framesIn(millis: Long, windowFocused: Boolean): Int {
        val scheduler = TestCoroutineScheduler()
        val window = object : WindowInfo {
            override val isWindowFocused = windowFocused
        }
        return ImageComposeScene(400, 100, coroutineContext = StandardTestDispatcher(scheduler)) {
            CompositionLocalProvider(LocalWindowInfo provides window) {
                MyApplicationTheme { PinBoxes(enteredPin = "12", isError = false, focused = true) }
            }
        }.use { scene ->
            fun framesUntil(end: Long): Int {
                var frames = 0
                while (scheduler.currentTime < end) {
                    scheduler.advanceTimeBy(FRAME_MILLIS)
                    scheduler.runCurrent()
                    // The UI thread does this in its own time, which the scheduler's does not wait for
                    Snapshot.sendApplyNotifications()
                    if (scene.hasInvalidations()) {
                        scene.render(scheduler.currentTime * 1_000_000)
                        frames++
                    }
                }
                return frames
            }
            scene.render(0)
            framesUntil(SETTLED_MILLIS)
            framesUntil(SETTLED_MILLIS + millis)
        }
    }

    private companion object {
        const val FRAME_MILLIS = 10L
        const val SETTLED_MILLIS = 3_000L
        const val MILLIS_OF_TEN_BLINKS = 5_500L
    }
}
