package com.nyx.nyxchat.ui.security

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.components.PinBackButton
import com.nyx.nyxchat.ui.components.PinEntryBody
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A PIN screen that can be left has the standard back arrow and no Cancel; the lock screen has neither. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w411dp-h891dp-mdpi")
class PinScreensBackTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val goBack = context.getString(R.string.settings_content_desc_back)
    private val cancel = context.getString(R.string.backup_action_cancel)

    private fun stepUpPrompt() = PinStepUpTestKit().pinStepUp.prompt(CoroutineScope(Dispatchers.Unconfined))

    @Test
    fun `the step-up prompt has the back arrow, which dismisses it, and no Cancel`() {
        val prompt = stepUpPrompt()
        var shown = true
        ComposeSemanticsHost {
            MyApplicationTheme { PinStepUpContent(prompt, PinStepUpUiState(), subtitle = "Why") }
        }.use { host ->
            assertFalse(host.hasText(cancel))
            host.click(host.nodeWithContentDescription(goBack))
            shown = prompt.state.value != null
        }
        assertFalse(shown)
    }

    @Test
    fun `a screen with the shared back button has its arrow and no Cancel`() {
        var clicks = 0
        ComposeSemanticsHost {
            MyApplicationTheme {
                PinEntryBody(
                    title = "Title",
                    subtitle = "Subtitle",
                    enteredPin = "",
                    isError = false,
                    onDigitPressed = {},
                    onBackspacePressed = {},
                    topBar = { PinBackButton(onClick = { clicks++ }) },
                )
            }
        }.use { host ->
            assertFalse(host.hasText(cancel))
            host.click(host.nodeWithContentDescription(goBack))
        }
        assertEquals(1, clicks)
    }

    @Test
    fun `a screen that cannot be left has no back arrow and no Cancel`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                PinEntryBody(
                    title = "Title",
                    subtitle = "Subtitle",
                    enteredPin = "",
                    isError = false,
                    onDigitPressed = {},
                    onBackspacePressed = {},
                )
            }
        }.use { host ->
            assertFalse(host.hasText(cancel))
            assertTrue(host.nodes().none { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(goBack) == true })
        }
    }
}
