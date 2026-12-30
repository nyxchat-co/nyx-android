package com.nyx.nyxchat.ui.call

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.login.LogInUiState
import com.nyx.nyxchat.ui.login.LogInViewModel
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class CallPinPadTest {

    @Test
    fun `a PIN accepted for one call does not open the pad of the next in the same window`() {
        val checks = mutableListOf<MutableStateFlow<LogInUiState>>()
        val shown = mutableStateOf(true)
        var verified = 0
        val pads = mutableListOf<LogInViewModel>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                if (shown.value) {
                    PinStep(onVerified = { verified++ }) { pad ->
                        viewModel(key = pad) {
                            val ui = MutableStateFlow(LogInUiState()).also(checks::add)
                            mock<LogInViewModel> {
                                on { uiState } doReturn ui
                                on { typedPin } doReturn ""
                            }.also(pads::add)
                        }
                    }
                }
            }
        }.use { host ->
            checks.single().value = LogInUiState(loginSuccess = true)
            host.settle()
            assertEquals(1, verified)

            shown.value = false
            host.settle()
            verify(pads.single()).forgetTypedPin()
            shown.value = true
            host.settle()
            assertEquals("the second pad waits for its own PIN", 1, verified)

            checks.last().value = LogInUiState(loginSuccess = true)
            host.settle()
            assertEquals(2, verified)
        }
    }
}
