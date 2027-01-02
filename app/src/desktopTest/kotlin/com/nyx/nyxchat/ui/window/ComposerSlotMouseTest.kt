package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseInjectionScope
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.chat.MessageInputSection
import com.nyx.nyxchat.ui.chat.VoiceCapture
import com.nyx.nyxchat.ui.chat.VoiceEvent
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test

/** Send and the mic grow in under a mouse that rests where they appear, and still take the next press. */
@OptIn(ExperimentalTestApi::class)
class ComposerSlotMouseTest {
    private val done = mutableListOf<String>()

    private fun window(content: @Composable () -> Unit, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            MyApplicationTheme {
                WindowModals {
                    WindowMenuHost(remember { WindowMenuState() }, Modifier.size(1000.dp, 760.dp)) {
                        WindowChatLook(alone = false) {
                            Box(Modifier.size(1000.dp, 760.dp), contentAlignment = Alignment.BottomCenter) { content() }
                        }
                    }
                }
            }
        }
        waitForIdle()
        mainClock.autoAdvance = false
        body()
    }

    private fun ComposeUiTest.mouse(thenMs: Long, act: MouseInjectionScope.() -> Unit) {
        onRoot().performMouseInput(act)
        mainClock.advanceTimeBy(thenMs)
        waitForIdle()
    }

    private fun ComposeUiTest.centreOf(label: String): Offset = onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot.center

    @Test
    fun `one locked voice note after another is recorded and sent without the mouse leaving the mic`() {
        var capture by mutableStateOf(VoiceCapture.IDLE)
        fun on(event: VoiceEvent, name: String) {
            done += name
            capture = capture.after(event)
        }
        window({
            MessageInputSection(
                fieldState = remember { TextFieldState() },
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
                recorderStarted = capture != VoiceCapture.IDLE,
                voiceCapture = capture,
                onVoicePress = { on(VoiceEvent.PRESS, "press") },
                onVoiceRelease = { on(VoiceEvent.END, "release") },
                onVoiceLock = { on(VoiceEvent.LOCK, "lock") },
                onVoiceSend = { on(VoiceEvent.END, "send") },
            )
        }) {
            val mic = centreOf("Record a voice message")
            // The button let go before the mic has given way to Send, and after
            val holds = listOf(100L, 1_000L, 100L, 1_000L)
            holds.forEach { hold ->
                mouse(600) {
                    moveTo(mic)
                    press()
                }
                mouse(hold) { moveTo(mic - Offset(0f, 300f)) }
                mouse(1_500) { release() }
                mouse(100) { moveTo(mic) }
                mouse(60) { press() }
                mouse(1_500) { release() }
            }

            assertEquals(List(holds.size) { listOf("press", "lock", "send") }.flatten(), done)
        }
    }
}
