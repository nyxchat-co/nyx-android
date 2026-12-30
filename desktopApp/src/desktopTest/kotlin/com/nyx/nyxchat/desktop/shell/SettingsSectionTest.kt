package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.ui.components.BottomNavItem
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.desktop.SETTINGS_PANE
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.window.settings.SettingsTopic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import kotlin.test.Test
import kotlin.test.assertFalse

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class SettingsSectionTest {
    private lateinit var navigation: NavHostController

    @Before
    fun mainRunsInline() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun mainRestored() = Dispatchers.resetMain()

    private fun shellTest(width: Int, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        var shown by mutableStateOf(true)
        setContent {
            if (shown) {
                MyApplicationTheme {
                    navigation = rememberNavController()
                    Box(Modifier.width(width.dp).height(600.dp)) {
                        TwoPaneShell(
                            list = { Text("The list") },
                            pane = {
                                composable("chat/Amy") { Text("Open chat Amy") }
                                composable(SETTINGS_PANE) { Text("Front page") }
                                composable(SettingsTopic.CHATS.route) { Text("Chats page") }
                                composable("security") { Text("Security page") }
                                composable("privacy") { Text("Privacy page") }
                                composable(CALLS_PANE) { Text("No calls chosen") }
                            },
                            paneNavigation = navigation,
                        )
                    }
                }
            }
        }
        waitForIdle()
        body()
        shown = false
        waitForIdle()
    }

    private fun ComposeUiTest.act(action: NavHostController.() -> Unit) {
        runOnIdle { navigation.action() }
        waitForIdle()
    }

    @Test
    fun `one page of Settings takes the place of another, and the chat below is there on the way back`() = shellTest(1000) {
        act { openInPane("chat/Amy") }
        act { openSettings() }
        onNodeWithText("Front page").assertIsDisplayed()

        act { openSettingsPage("security") }
        act { openSettingsPage("privacy") }
        act { popBackStack() }
        onNodeWithText("Front page").assertIsDisplayed()

        act { openSettingsPage("privacy") }
        act { closeSettings() }
        onNodeWithText("Open chat Amy").assertIsDisplayed()
    }

    @Test
    fun `the calls take the place of Settings and Settings of the calls`() = shellTest(1000) {
        act { openCalls() }
        act { openSettings() }
        assertFalse(navigation.holds(CALLS_PANE))

        act { openCalls() }

        assertFalse(navigation.holds(SETTINGS_PANE))
        onNodeWithText("No calls chosen").assertIsDisplayed()
    }

    @Test
    fun `a chat that is deleted below Settings leaves the open page on the screen`() = shellTest(1000) {
        act { openInPane("chat/Amy") }
        act { openSettings() }
        act { openSettingsPage(SettingsTopic.CHATS.route) }

        act { popInPane("chat/Amy", inclusive = true) }

        onNodeWithText("Chats page").assertIsDisplayed()
        assertFalse(navigation.holds("chat/Amy"))
    }

    @Test
    fun `a page that is left is gone at once, so a second Escape cannot reach it`() = shellTest(1000) {
        act { openSettings() }
        act { openSettingsPage("security") }

        mainClock.autoAdvance = false
        runOnUiThread { navigation.popBackStack() }
        repeat(3) { mainClock.advanceTimeByFrame() }

        onNodeWithText("Security page").assertDoesNotExist()
        mainClock.autoAdvance = true
    }

    @Test
    fun `Chats in the rail leaves a page that was opened outside Settings`() = shellTest(1000) {
        act { openInPane("chat/Amy") }
        act { navigate(SettingsTopic.CHATS.route) }

        act { openSection(BottomNavItem.CHATS) }

        onNodeWithText("Open chat Amy").assertIsDisplayed()
    }

    @Test
    fun `a narrow window shows the list of Settings until a section is chosen`() = shellTest(600) {
        act { openSettings() }
        onNodeWithText("The list").assertIsDisplayed()

        act { openSettingsPage("security") }
        onNodeWithText("Security page").assertIsDisplayed()
        onNodeWithText("The list").assertDoesNotExist()

        act { popBackStack() }
        onNodeWithText("The list").assertIsDisplayed()
    }
}
