package com.nyx.nyxchat.ui.components

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ErrorStateUiTest {

    @Test
    fun `should show the title and the sentence, and fire Retry once when it is tapped`() {
        var retries = 0
        ComposeSemanticsHost {
            MyApplicationTheme {
                ErrorState(title = "Couldn't load chats", message = "Check your connection and try again.", onRetry = { retries++ })
            }
        }.use { host ->
            assertTrue(host.hasText("Couldn't load chats"))
            assertTrue(host.hasText("Check your connection and try again."))

            host.click(host.nodeWithText("Retry"))

            assertEquals(1, retries)
        }
    }

    @Test
    fun `should fire the secondary action, and leave Retry out when there is nothing to retry`() {
        var secondary = 0
        ComposeSemanticsHost {
            MyApplicationTheme {
                ErrorState(
                    title = "Couldn't load this organisation",
                    message = "Something went wrong.",
                    onRetry = null,
                    secondaryAction = ErrorStateAction("Back to directory") { secondary++ },
                )
            }
        }.use { host ->
            assertFalse(host.hasText("Retry"))

            host.click(host.nodeWithText("Back to directory"))

            assertEquals(1, secondary)
        }
    }
}
