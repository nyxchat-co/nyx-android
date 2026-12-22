package com.nyx.nyxchat.ui.login

import androidx.compose.runtime.Composable
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The login is drawn before the PIN opens the data keys, so both of its pages greet with no name. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class LogInGreetingUiTest {

    private val screens: Map<String, @Composable () -> Unit> = mapOf(
        "PIN pad" to {
            PinInputSection(
                isError = false,
                errorMessage = "",
                isLockedOut = false,
                lockoutMessage = "",
                shouldResetPin = false,
                initialPin = "",
                onPinChange = {},
                onPinResetHandled = {},
            )
        },
        "fingerprint page" to { FingerprintColumn(onUsePinClick = {}, onFingerprintClick = {}) },
    )

    @Test
    fun `each page greets with the time of day alone`() {
        val application = RuntimeEnvironment.getApplication()
        val greetings = listOf(R.string.greeting_good_morning, R.string.greeting_good_afternoon, R.string.greeting_good_evening).map(application::getString)

        screens.forEach { (name, screen) ->
            ComposeSemanticsHost { MyApplicationTheme { screen() } }.use { host ->
                assertEquals("greetings on the $name", 1, greetings.count(host::hasText))
            }
        }
    }
}
