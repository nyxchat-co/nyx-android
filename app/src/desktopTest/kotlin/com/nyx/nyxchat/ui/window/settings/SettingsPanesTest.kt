package com.nyx.nyxchat.ui.window.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import com.nyx.nyxchat.domain.devices.DeviceLeaver
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.LeftNotice
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.chats.HistoryBanner
import com.nyx.nyxchat.ui.chats.HistoryBannerViewModel
import com.nyx.nyxchat.ui.duress.DuressPinUiState
import com.nyx.nyxchat.ui.duress.DuressPinViewModel
import com.nyx.nyxchat.ui.hidden.HiddenCodeUiState
import com.nyx.nyxchat.ui.hidden.HiddenCodeViewModel
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.settings.SettingsUiState
import com.nyx.nyxchat.ui.settings.SettingsViewModel
import com.nyx.nyxchat.ui.settings.UnlinkDeviceViewModel
import com.nyx.nyxchat.ui.settings.tor.TorSettingsUiState
import com.nyx.nyxchat.ui.settings.tor.TorSettingsViewModel
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.window.PinPanel
import com.nyx.nyxchat.ui.window.WindowMenuHost
import com.nyx.nyxchat.ui.window.WindowMenuState
import com.nyx.nyxchat.ui.window.WindowModals
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class SettingsPanesTest {

    @Before
    fun mainRunsInline() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun mainRestored() = Dispatchers.resetMain()

    private fun window(content: @Composable () -> Unit, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            MyApplicationTheme {
                WindowModals {
                    WindowMenuHost(remember { WindowMenuState() }) { content() }
                }
            }
        }
        waitForIdle()
        body()
    }

    private fun settings(state: SettingsUiState = SettingsUiState(displayName = "Sam")) = mock<SettingsViewModel> {
        on { uiState } doReturn MutableStateFlow(state)
    }

    /** The six boxes of a PIN, which hold the keyboard. */
    private fun ComposeUiTest.type(keys: List<Key>) {
        onNodeWithContentDescription("digits entered", substring = true).performKeyInput { keys.forEach { pressKey(it) } }
        waitForIdle()
    }

    @Test
    fun `a page belongs to its section`() {
        val sections = mapOf(
            "settings" to null,
            "settings/profile" to SettingsTopic.PROFILE,
            Destinations.CHANGE_PIN to SettingsTopic.SECURITY,
            Destinations.DURESS_PIN to SettingsTopic.SECURITY,
            Destinations.HIDDEN_CODE to SettingsTopic.SECURITY,
            Destinations.TOR_SETTINGS to SettingsTopic.PRIVACY,
            Destinations.TOR_ADVANCED to SettingsTopic.PRIVACY,
            Destinations.LINKED_DEVICES to SettingsTopic.COMPUTER,
            Destinations.LICENCES to SettingsTopic.ABOUT,
            "chat/{conversationId}" to null,
        )

        sections.forEach { (route, section) -> assertEquals(route, section, SettingsTopic.of(route)) }
    }

    @Test
    fun `the title of the list has the height of the other lists' titles above the first row`() = window({ SettingsListPane(null, settings(), {}) }) {
        val row = onNode(hasText("Sam") and hasClickAction()).getUnclippedBoundsInRoot()
        assertEquals(54f, row.top.value, 0.5f)
    }

    @Test
    fun `the list marks the open section and opens the one clicked`() {
        val opened = mutableListOf<SettingsTopic>()
        val viewModel = settings()

        window({ SettingsListPane(SettingsTopic.SECURITY, viewModel, onOpen = { opened += it }) }) {
            onNodeWithText("Security").assertIsSelected()

            onNodeWithText("This computer").performClick()
            onNodeWithText("Sam").performClick()

            assertEquals(listOf(SettingsTopic.COMPUTER, SettingsTopic.PROFILE), opened)
        }
    }

    @Test
    fun `a value is picked from the menu of its row`() {
        val viewModel = settings()

        window({ ChatsPage(SettingsUiState(mediaQuality = MediaQuality.STANDARD), viewModel, back = null) }) {
            onNodeWithContentDescription("Media quality").performClick()
            onNodeWithText("HD").performClick()

            verify(viewModel).onMediaQualitySelected(MediaQuality.HD)
        }
    }

    @Test
    fun `a level card asks for its level`() {
        val tor = mock<TorSettingsViewModel> {
            on { uiState } doReturn MutableStateFlow(TorSettingsUiState(torForAllAvailable = true))
        }
        val viewModel = settings()

        window({ PrivacyPage(SettingsUiState(), viewModel, tor, onAdvanced = {}, back = null) }) {
            onNodeWithText("Standard").assertIsSelected()

            onNodeWithText("Maximum").performClick()

            verify(tor).onPrivacyLevelSelected(PrivacyLevel.MAXIMUM)
        }
    }

    @Test
    fun `typed digits reach the panel once each, a held key too, and Cancel closes it`() {
        val typed = mutableListOf<String>()
        var closed = 0

        window({
            PinPanel("Title", "Subtitle", enteredPin = "", isError = false, message = null, onDigit = { typed += it }, onBackspace = {}, onDismiss = { closed++ })
        }) {
            onNodeWithContentDescription("digits entered", substring = true).performKeyInput {
                keyDown(Key.One)
                // Long enough for the key to repeat
                advanceEventTime(2_000)
                keyUp(Key.One)
                pressKey(Key.Two)
            }
            onNodeWithText("Cancel").performClick()
            waitForIdle()

            assertEquals(listOf("1", "2"), typed)
            assertEquals(1, closed)
        }
    }

    @Test
    fun `the levels are there when the profile cannot be read, the choices that come with it are not`() {
        val tor = mock<TorSettingsViewModel> {
            on { uiState } doReturn MutableStateFlow(TorSettingsUiState(torForAllAvailable = true))
        }

        window({ PrivacyPage(SettingsUiState(isLoading = false, loadFailed = true), settings(), tor, onAdvanced = {}, back = null) }) {
            onNodeWithText("Maximum").assertExists()
            onNodeWithText("Link previews", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun `nothing says that a duress PIN or a secret code is set before the PIN is given`() {
        val prompt = PinStepUp(mock()).prompt(CoroutineScope(Dispatchers.Main))
        val duress = mock<DuressPinViewModel> {
            on { uiState } doReturn MutableStateFlow(DuressPinUiState(unlocked = false, isSet = true))
            on { events } doReturn MutableSharedFlow()
            on { stepUp } doReturn prompt
        }
        val code = mock<HiddenCodeViewModel> {
            on { uiState } doReturn MutableStateFlow(HiddenCodeUiState(unlocked = false, isSet = true))
            on { events } doReturn MutableSharedFlow()
            on { stepUp } doReturn prompt
        }

        window({
            DuressPinPanel(duress, onClose = {})
            SecretCodePanel(code, onClose = {})
        }) {
            onAllNodes(hasText("", substring = true)).assertCountEquals(0)
        }
    }

    private fun unlink(leaver: DeviceLeaver = mock()) = UnlinkDeviceViewModel(
        leaver = Lazy { leaver },
        left = LeftNotice.None,
        pinStepUp = PinStepUp(mock { onBlocking { invoke(any()) } doReturn ValidatePinUseCase.Result.Success }),
        appScope = CoroutineScope(Dispatchers.Main),
    )

    private fun history(at: HistoryState, owed: OwedHistory = mock()): HistoryBannerViewModel {
        whenever(owed.state) doReturn MutableStateFlow(at)
        return HistoryBannerViewModel(owed)
    }

    @Test
    fun `the history can be fetched by hand while it may be missing, and not while it comes`() {
        for ((at, says, offered) in listOf(
            Triple(HistoryState.UNSURE, "Wi-Fi network", true),
            Triple(HistoryState.NO_SPACE, "enough free space", true),
            Triple(HistoryState.ASKING, "Waiting for your phone to answer", false),
            Triple(HistoryState.RECEIVING, "Receiving your messages", false),
        )) {
            val owed = mock<OwedHistory>()

            window({ ComputerPage(history(at, owed), unlink(), back = null) }) {
                onNodeWithText(says, substring = true).assertExists()
                val button = onAllNodesWithText("Transfer history")
                button.assertCountEquals(if (offered) 1 else 0)
                if (offered) button[0].performClick()
            }

            verify(owed, times(if (offered) 1 else 0)).tryNow()
        }
    }

    @Test
    fun `the strip over the chats claims nothing of a history that may be here, and says why one does not come`() {
        for ((at, says) in listOf(
            HistoryState.UNSURE to null,
            HistoryState.SETTLED to null,
            HistoryState.WAITING to "waiting",
            HistoryState.FAILED to "waiting",
            HistoryState.ON_TAP to "on tap",
            HistoryState.ASKING to "asking",
            HistoryState.NO_SPACE to "no space",
        )) {
            val texts = mapOf("waiting" to R.string.desktop_history_banner, "on tap" to R.string.desktop_history_on_tap, "asking" to R.string.desktop_history_waiting, "no space" to R.string.desktop_setup_no_space)
            var shown = emptyMap<String, String>()

            window({
                shown = texts.mapValues { stringResource(it.value) }
                HistoryBanner(history(at), waiting = texts.getValue("waiting"), onTap = texts.getValue("on tap"), asking = texts.getValue("asking"), noSpace = texts.getValue("no space"))
            }) {
                for ((name, text) in shown) onAllNodesWithText(text).assertCountEquals(if (name == says) 1 else 0)
            }
        }
    }

    @Test
    fun `unlinking asks for the PIN and then whether to unlink`() {
        val leaver = mock<DeviceLeaver>()
        val unlink = unlink(leaver)

        window({ ComputerPage(history(HistoryState.SETTLED), unlink, back = null) }) {
            onNodeWithText("Message history").assertDoesNotExist()
            onNodeWithText("Unlink this computer").performClick()
            onNodeWithText("Unlink this computer?").assertDoesNotExist()

            type(listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six))

            onNodeWithText("Unlink this computer?").assertExists()
            verifyBlocking(leaver, never()) { leave(anyOrNull()) }

            onNodeWithText("Unlink").performClick()
            waitForIdle()

            verifyBlocking(leaver) { leave(null) }
        }
    }
}
