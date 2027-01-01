package com.nyx.nyxchat.ui.settings

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.domain.devices.OwnDevice
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class RelinkQuestionTest {

    private val taps = mutableListOf<String>()

    private fun ComposeUiTest.pressBoth() {
        onNodeWithText("Unlink").performClick()
        onNodeWithText("Not now").performClick()
        mainClock.advanceTimeByFrame()
    }

    @Test
    fun `it takes no tap in its first second`() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            MyApplicationTheme {
                RelinkQuestion(
                    devices = listOf(OwnDevice("d1", "Tablet", "android", false, "did:peer:l1", "did:peer:l2")),
                    onUnlink = { taps += "unlink" },
                    onKeep = { taps += "keep" },
                    onClose = { taps += "close" },
                    windowFocused = { true },
                )
            }
        }
        mainClock.advanceTimeBy(100)
        pressBoth()
        assertEquals(emptyList<String>(), taps)

        mainClock.advanceTimeBy(1_100)
        pressBoth()

        assertEquals(listOf("unlink", "keep"), taps)
    }
}
