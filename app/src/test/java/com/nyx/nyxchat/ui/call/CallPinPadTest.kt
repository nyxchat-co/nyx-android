package com.nyx.nyxchat.ui.call

import androidx.compose.runtime.mutableStateOf
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.login.LogInUiState
import com.nyx.nyxchat.ui.login.LogInViewModel
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.Cipher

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

    @Test
    fun `the pad has Nyx's fingerprint key only where the login offers it, says why the PIN came first, and never enrols`() {
        for (offered in listOf(true, false)) {
            val login: LogInViewModel = mock {
                on { uiState } doReturn MutableStateFlow(LogInUiState(offersFingerprint = offered, pinFirst = offered))
                on { typedPin } doReturn ""
            }
            ComposeSemanticsHost { MyApplicationTheme { PinStep(onVerified = {}) { login } } }.use { host ->
                verify(login).loadUserData(onCallPad = true)
                verify(login).onPadInFront()
                assertEquals(offered, host.hasText(text(R.string.login_pin_first)))
                val keys = host.nodes().count { it.config.toString().contains(text(R.string.content_desc_fingerprint_button)) }
                assertEquals(if (offered) 1 else 0, keys)
                if (offered) {
                    host.click(host.nodeWithContentDescription(text(R.string.content_desc_fingerprint_button)))
                    verify(login).requestBiometricAuthentication()
                }
            }
        }
    }

    @Test
    fun `the pad raises the prompt the login asks for`() {
        val login: LogInViewModel = mock {
            on { uiState } doReturn MutableStateFlow(LogInUiState(showBiometricPrompt = true, biometricCipher = Cipher.getInstance("AES/GCM/NoPadding")))
            on { typedPin } doReturn ""
        }
        ComposeSemanticsHost { MyApplicationTheme { PinStep(onVerified = {}) { login } } }.use {
            // This window cannot host a system prompt, so the pad says it ended
            verify(login).onBiometricCancelled()
        }
    }

    @Test
    fun `the call window can host the system's fingerprint prompt`() {
        assertTrue(FragmentActivity::class.java.isAssignableFrom(CallActivity::class.java))
    }

    private fun text(id: Int): String = RuntimeEnvironment.getApplication().getString(id)
}
