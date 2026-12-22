package com.nyx.nyxchat.ui.welcome

import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Welcome page on a small phone held upright: everything up to Set up fits without a scroll. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w360dp-h720dp-port-mdpi")
class WelcomeLayoutUiTest {

    @Test
    fun `Set up is on screen without scrolling on a small phone`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                WelcomeContent(
                    currentLanguageCode = "EN",
                    changeLanguageLabel = "Change language",
                    isLoading = false,
                    onLanguageClick = {},
                    onRestoreClick = {},
                    onSetupClick = {},
                )
            }
        }.use { host ->
            val screen = host.nodes().first().boundsInRoot
            val setUp = host.nodeWithText(RuntimeEnvironment.getApplication().getString(R.string.welcome_set_up)).boundsInRoot
            // A node scrolled out of view is clipped to an empty rectangle
            assertTrue("Set up is not fully on screen: $setUp", setUp.height > 0 && setUp.bottom <= screen.bottom)
        }
    }
}
