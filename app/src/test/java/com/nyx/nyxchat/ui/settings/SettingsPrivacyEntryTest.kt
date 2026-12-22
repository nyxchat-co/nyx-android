package com.nyx.nyxchat.ui.settings

import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings has a privacy level row in Privacy, which says when nothing can wake the closed app, and no Advanced section. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SettingsPrivacyEntryTest {

    private fun screen(state: SettingsUiState, onPrivacyLevelClick: () -> Unit = {}, capabilities: PlatformCapabilities = PlatformCapabilities, block: (ComposeSemanticsHost) -> Unit) {
        ComposeSemanticsHost {
            MyApplicationTheme {
                SettingsContent(
                    state = state,
                    bottomContentPadding = 0.dp,
                    onEditDisplayName = {},
                    onDisplayNameDraftChange = {},
                    onDisplayNameSave = {},
                    onDisplayNameCancel = {},
                    onChangePin = {},
                    onDuressPin = {},
                    onPresenceCheck = {},
                    onSecretCode = {},
                    onBiometricToggle = {},
                    onLockTimeoutClick = {},
                    onLinkPreviewToggle = {},
                    onIncognitoKeyboardToggle = {},
                    onScreenSecurityToggle = {},
                    onDefaultChatTimerClick = {},
                    onMediaQualityClick = {},
                    onDoubleTapClick = {},
                    onMessageTextSizeClick = {},
                    onSetScreenLock = {},
                    onAllowNotificationsClick = {},
                    onAllowFullScreenIntentClick = {},
                    onAllowLockScreenCallsClick = {},
                    onCreateBackupClick = {},
                    onTransferClick = {},
                    onLinkedDevicesClick = {},
                    onStorageClick = {},
                    onPrivacyLevelClick = onPrivacyLevelClick,
                    onLanguageClick = {},
                    onTermsClick = {},
                    onLicencesClick = {},
                    onDeleteAccountClick = {},
                    onChangePicture = {},
                    onRemovePicture = {},
                    capabilities = capabilities,
                )
            }
        }.use(block)
    }

    @Test
    fun `should open the privacy level screen from the Privacy section once per tap, and have no Advanced section`() {
        var privacyLevel = 0
        screen(SettingsUiState(isLoading = false, displayName = "Mark"), onPrivacyLevelClick = { privacyLevel++ }) { host ->
            assertTrue(host.hasText("Standard, Medium or Maximum"))
            assertFalse(host.hasText("Advanced"))
            assertFalse(host.hasText("Receive messages when the app is closed"))

            host.click(host.nodeWithText("Privacy level"))
        }
        assertEquals(1, privacyLevel)
    }

    @Test
    fun `should say messages arrive only while Nyx is open when nothing can wake the closed app, except at Maximum`() {
        listOf(
            PrivacyLevel.STANDARD to true,
            PrivacyLevel.TOR to true,
            PrivacyLevel.MAXIMUM to false,
        ).forEach { (level, shown) ->
            screen(SettingsUiState(isLoading = false, displayName = "Mark", privacyLevel = level, isClosedAppDeliveryMissing = true)) { host ->
                assertEquals("$level", shown, host.hasText("Messages arrive only while Nyx is open. To get them when Nyx is closed, this phone needs Google Play services or a UnifiedPush app such as ntfy. Maximum needs neither."))
            }
        }
        screen(SettingsUiState(isLoading = false, displayName = "Mark", isClosedAppDeliveryMissing = false)) { host ->
            assertFalse(host.hasText("Messages arrive only while Nyx is open. To get them when Nyx is closed, this phone needs Google Play services or a UnifiedPush app such as ntfy. Maximum needs neither."))
        }
    }

    @Test
    fun `should name only a push app when the build has no Google push`() {
        val withPlayServices = "Messages arrive only while Nyx is open. To get them when Nyx is closed, this phone needs Google Play services or a UnifiedPush app such as ntfy. Maximum needs neither."
        val pushAppOnly = "Messages arrive only while Nyx is open. To get them when Nyx is closed, this phone needs a UnifiedPush app such as ntfy. Maximum needs none."
        listOf(GooglePush.AVAILABLE to withPlayServices, GooglePush.NO_PLAY_SERVICES to withPlayServices, GooglePush.ABSENT to pushAppOnly).forEach { (googlePush, text) ->
            screen(SettingsUiState(isLoading = false, displayName = "Mark", isClosedAppDeliveryMissing = true, googlePush = googlePush)) { host ->
                assertTrue("$googlePush", host.hasText(text))
            }
        }
    }

    @Test
    fun `should offer every row on a phone`() {
        screen(SettingsUiState(isLoading = false, displayName = "Mark")) { host ->
            listOf("Create backup file", "Transfer to a new phone", "Presence check", "Incognito keyboard", "Screen security", "Storage", "Erase everything").forEach { row ->
                assertTrue(row, host.hasText(row))
            }
        }
    }

    @Test
    fun `should leave out what a linked desktop cannot do and keep its linked devices, PIN and privacy level rows`() {
        val linkedDesktop = object : PlatformCapabilities {
            override val canExportAccount = false
            override val canDeleteAccount = false
            override val canBlockCapture = false
            override val canHideKeyboardLearning = false
            override val canCheckPresence = false
            override val canManageStorage = false
        }
        screen(SettingsUiState(isLoading = false, displayName = "Mark"), capabilities = linkedDesktop) { host ->
            listOf("Create backup file", "Transfer to a new phone", "Presence check", "Incognito keyboard", "Screen security", "Storage", "Erase everything").forEach { row ->
                assertFalse(row, host.hasText(row))
            }
            listOf("Linked devices", "Change PIN", "Privacy level", "Secret code").forEach { row ->
                assertTrue(row, host.hasText(row))
            }
        }
    }
}
