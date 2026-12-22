package com.nyx.nyxchat.ui.whistles.directory

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import dev.chrisbanes.haze.HazeState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The external-link confirmation on an organisation's page blurs the page behind it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class OrgDetailHazeTest {

    @Test
    fun `should blur behind the link confirmation while a link is pending`() {
        val modal = HazeState()
        var state by mutableStateOf(OrgDetailUiState(isLoading = false, error = null))
        ComposeSemanticsHost {
            MyApplicationTheme {
                OrgDetailContent(
                    state = state,
                    onBackClick = {},
                    onRetryClick = {},
                    onStartWhistleClick = {},
                    onLinkClick = {},
                    onLinkDismiss = {},
                    onLinkConfirmed = {},
                    modalHazeState = modal,
                )
            }
        }.use { host ->
            assertEquals(0, modal.areas.size)

            state = state.copy(pendingLinkUrl = "https://example.org/policy")
            host.settle()
            assertEquals(1, modal.areas.size)

            state = state.copy(pendingLinkUrl = null)
            host.settle()
            assertEquals(0, modal.areas.size)
        }
    }
}
