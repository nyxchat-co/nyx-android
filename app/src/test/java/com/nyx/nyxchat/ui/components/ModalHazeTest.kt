package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.call.CallIpSheet
import com.nyx.nyxchat.ui.security.SecurityWarningDialog
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.welcome.components.LanguageSelectionModal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every full-screen modal registers with the app root's [ModalHazeHost] while it shows, and not
 * once it is gone, so the root blurs the app behind it. The modal sits in a window of its own and
 * draws no blur itself. The screens that own these modals are pinned in their own tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ModalHazeTest {

    @Test
    fun `should blur behind the language modal`() {
        val modal = ModalHazeHost()
        ComposeSemanticsHost {
            MyApplicationTheme {
                CompositionLocalProvider(LocalModalHaze provides modal) {
                    LanguageSelectionModal(
                        languages = listOf(Language(code = "en", displayName = "English", isSelected = true)),
                        onLanguageSelected = {},
                        onDismiss = {},
                    )
                }
            }
        }.use { host ->
            host.settle()
            assertEquals(1, modal.openCount)
        }
    }

    @Test
    fun `should blur behind the info modal only while it is visible`() {
        val modal = ModalHazeHost()
        ComposeSemanticsHost {
            MyApplicationTheme {
                CompositionLocalProvider(LocalModalHaze provides modal) {
                    InfoModal(
                        isVisible = true,
                        title = "Title",
                        message = "Message",
                        primaryButtonText = "OK",
                        onPrimaryClick = {},
                        onDismiss = {},
                    )
                    InfoModal(
                        isVisible = false,
                        title = "Hidden",
                        message = "Hidden",
                        primaryButtonText = "OK",
                        onPrimaryClick = {},
                        onDismiss = {},
                    )
                }
            }
        }.use { host ->
            host.settle()
            assertEquals(1, modal.openCount)
        }
    }

    @Test
    fun `a call window blurs behind the question about the IP address only while it is asked`() {
        var asking by mutableStateOf(true)
        lateinit var modal: ModalHazeHost
        ComposeSemanticsHost {
            MyApplicationTheme {
                ModalHazeWindow {
                    modal = checkNotNull(LocalModalHaze.current)
                    if (asking) CallIpSheet(confirmLabel = "Answer", onConfirm = {}, onDismiss = {})
                }
            }
        }.use { host ->
            host.settle()
            assertEquals(1, modal.openCount)
            assertNotEquals(Modifier, Modifier.blurBehindModals(modal))

            asking = false
            host.settle()
            assertEquals(0, modal.openCount)
            assertEquals(Modifier, Modifier.blurBehindModals(modal))
        }
    }

    @Test
    fun `should blur behind the security warning, medium and high risk alike`() {
        for (level in listOf(DeviceIntegrity.ThreatLevel.MEDIUM, DeviceIntegrity.ThreatLevel.HIGH)) {
            val modal = ModalHazeHost()
            ComposeSemanticsHost {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalModalHaze provides modal) {
                        SecurityWarningDialog(
                            securityState = DeviceIntegrity(isSecure = false, isRooted = true, threatLevel = level),
                            finding = DeviceIntegrity.Finding.ROOTED,
                            onAcknowledge = {},
                            onDismiss = {},
                            onExitApp = {},
                        )
                    }
                }
            }.use { host ->
                host.settle()
                assertEquals("$level", 1, modal.openCount)
            }
        }
    }
}
