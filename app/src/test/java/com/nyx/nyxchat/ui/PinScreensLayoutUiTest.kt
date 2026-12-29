package com.nyx.nyxchat.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.login.PinInputSection
import com.nyx.nyxchat.ui.pinsetup.PinSetupContent
import com.nyx.nyxchat.ui.security.PinStepUpContent
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.PinStepUpUiState
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every PIN screen draws its keys through [com.nyx.nyxchat.ui.components.PinEntryBody], so at one
 * window size each key has the same size and place on the PIN setup (which the change-PIN and
 * duress-PIN screens render too), the login and the step-up prompt, whatever sits above them.
 * The screens sit in the app's root Scaffold under system bars, as they do on a device, so a
 * screen that adds the bars' insets a second time moves its keys.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PinScreensLayoutUiTest {

    private val keyTags = ("0123456789".map { NyxTestTags.pinKey(it.toString()) } + NyxTestTags.PIN_KEY_BACKSPACE)

    private val statusBar = 24
    private val navigationBar = 48

    private val longExplainer = "Typing this PIN instead of your own erases Nyx on this phone for good and leaves the app as if newly installed."

    private val screens: Map<String, @Composable () -> Unit> = mapOf(
        "setup" to {
            PinSetupContent(
                title = "Set a\nlogin PIN",
                subtitle = "This pin code will be used every time you want to unlock the Nyx app.",
                enteredPin = "12",
                isError = false,
                onDigitPressed = {},
                onBackspacePressed = {},
                statusMessage = "Confirm your PIN",
            )
        },
        "duress" to {
            PinSetupContent(
                title = "Duress PIN",
                subtitle = longExplainer,
                enteredPin = "12",
                isError = false,
                onDigitPressed = {},
                onBackspacePressed = {},
                topBar = { Text("Back") },
            )
        },
        "login" to {
            PinInputSection(
                isError = true,
                errorMessage = "Wrong PIN",
                isLockedOut = false,
                lockoutMessage = "",
                shouldResetPin = false,
                initialPin = "12",
                onPinChange = {},
                onPinResetHandled = {},
            )
        },
        "login with the PIN first" to {
            PinInputSection(
                isError = false,
                errorMessage = "",
                isLockedOut = false,
                lockoutMessage = "",
                shouldResetPin = false,
                initialPin = "",
                onPinChange = {},
                onPinResetHandled = {},
                subtitle = stringResource(R.string.login_pin_first),
                onFingerprintClick = {},
            )
        },
    )

    private val stepUp: @Composable () -> Unit = {
        val prompt = PinStepUpTestKit().pinStepUp.prompt(CoroutineScope(Job() + Dispatchers.Unconfined))
        PinStepUpContent(prompt, PinStepUpUiState(enteredPin = "12"), "Enter your PIN to continue")
    }

    /** The keys of [screen] under system bars; the step-up prompt has a window of its own and takes the bars itself. */
    private fun keyBounds(screen: @Composable () -> Unit, inAppRoot: Boolean = true): List<Rect> = ComposeSemanticsHost {
        MyApplicationTheme {
            if (inAppRoot) {
                Scaffold { padding -> Box(Modifier.padding(padding)) { screen() } }
            } else {
                screen()
            }
        }
    }.use { host ->
        val bars = Insets.of(0, statusBar, 0, navigationBar)
        ViewCompat.dispatchApplyWindowInsets(host.view, WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.systemBars(), bars).build())
        host.settle()
        keyTags.map { tag -> host.nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == tag }.boundsInRoot }
    }

    private fun assertEveryScreenHasTheSameKeys() {
        val bounds = screens.mapValues { (_, screen) -> keyBounds(screen) } + ("step-up" to keyBounds(stepUp, inAppRoot = false))

        // The two weighted spacers above the keys split an odd remainder by whole pixels, so a screen
        // can sit one pixel off another; the keys' sizes never differ
        val setup = bounds.getValue("setup")
        bounds.forEach { (name, keys) ->
            assertEquals("the number of keys of $name", setup.size, keys.size)
            keys.zip(setup).forEach { (key, expected) ->
                assertEquals("the size of a key of $name", expected.size, key.size)
                assertEquals("the left of a key of $name", expected.left, key.left, 1f)
                assertEquals("the top of a key of $name", expected.top, key.top, 1f)
            }
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-mdpi")
    fun `every PIN screen puts each key in the same place at the same size`() = assertEveryScreenHasTheSameKeys()

    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    fun `a window too short for the full keypad gives every PIN screen the same smaller keys whatever its header holds`() = assertEveryScreenHasTheSameKeys()
}
