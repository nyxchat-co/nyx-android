package com.nyx.nyxchat.ui.login

import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The login's PIN pad: its fingerprint key, and the line where the PIN comes before the fingerprint. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class LogInPinFirstUiTest {

    private fun text(id: Int): String = RuntimeEnvironment.getApplication().getString(id)

    private fun pad(pinFirst: Boolean, offersFingerprint: Boolean = pinFirst, check: (ComposeSemanticsHost, LogInViewModel) -> Unit) {
        val viewModel: LogInViewModel = mock {
            on { uiState } doReturn MutableStateFlow(
                LogInUiState(isLoading = false, biometricsEnabled = true, showPinInput = true, pinFirst = pinFirst, offersFingerprint = offersFingerprint),
            )
            on { typedPin } doReturn ""
        }
        ComposeSemanticsHost {
            MyApplicationTheme { LogInScreen(navigationHandler = mock(), viewModel = viewModel, routeToResume = { null }) }
        }.use { host -> check(host, viewModel) }
    }

    @Test
    fun `the pad says why the PIN comes first, and its fingerprint key opens the prompt`() = pad(pinFirst = true) { host, viewModel ->
        assertTrue(host.hasText(text(R.string.login_pin_first)))
        assertFalse(host.hasText(text(R.string.login_enter_passcode_instruction)))

        host.click(host.nodeWithContentDescription(text(R.string.content_desc_fingerprint_button)))

        verify(viewModel).requestBiometricAuthentication()
    }

    @Test
    fun `the ordinary pad has the fingerprint key whenever the fingerprint is offered`() = pad(pinFirst = false, offersFingerprint = true) { host, viewModel ->
        assertTrue(host.hasText(text(R.string.login_enter_passcode_instruction)))

        host.click(host.nodeWithContentDescription(text(R.string.content_desc_fingerprint_button)))

        verify(viewModel).requestBiometricAuthentication()
    }

    @Test
    fun `the login screen says when its pad is in front`() = pad(pinFirst = false) { _, viewModel ->
        verify(viewModel).onPadInFront()
    }

    @Test
    fun `the pad has no line and no fingerprint key otherwise`() = pad(pinFirst = false) { host, _ ->
        assertTrue(host.hasText(text(R.string.login_enter_passcode_instruction)))
        assertFalse(host.hasText(text(R.string.login_pin_first)))
        assertEquals(0, host.nodes().count { it.config.toString().contains(text(R.string.content_desc_fingerprint_button)) })
    }
}
