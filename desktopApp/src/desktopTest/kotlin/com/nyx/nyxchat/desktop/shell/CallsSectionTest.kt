package com.nyx.nyxchat.desktop.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.desktop.SETTINGS_PANE
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class CallsSectionTest {
    private lateinit var navigation: NavHostController

    /** Whether the open chat is in the foreground, which is what lets it mark its messages read. */
    private var chatStarted = false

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
                            list = { open -> Text("The list", Modifier.clickable { open("chat/Amy") }) },
                            pane = {
                                composable("chat/Amy") { entry ->
                                    ReportsStarted(entry)
                                    Text("Open chat Amy")
                                }
                                composable(Destinations.ATTACHMENT_VIEWER_ROUTE) { Text("A photo") }
                                composable(SETTINGS_PANE) { Text("Settings") }
                                composable(CALLS_PANE) { Text("No calls chosen") }
                                composable(Destinations.CALL_INFO_ROUTE) { Text("Calls of ${if (LocalPaneAlone.current) "one, alone" else "one"}") }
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

    /** Watches its destination the way the chat does. */
    @Composable
    private fun ReportsStarted(owner: LifecycleOwner) {
        DisposableEffect(owner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) chatStarted = true
                if (event == Lifecycle.Event.ON_STOP) chatStarted = false
            }
            owner.lifecycle.addObserver(observer)
            onDispose { owner.lifecycle.removeObserver(observer) }
        }
    }

    private fun ComposeUiTest.act(action: NavHostController.() -> Unit) {
        runOnIdle { navigation.action() }
        waitForIdle()
    }

    @Test
    fun `the calls lie over the open chat, which stops reading until the way back to Chats`() = shellTest(1000) {
        act { openInPane("chat/Amy") }
        assertEquals(true, chatStarted)

        act { openCalls() }
        onNodeWithText("No calls chosen").assertIsDisplayed()
        onNodeWithText("Open chat Amy").assertDoesNotExist()
        assertFalse(chatStarted)

        act { openCallsOf("one") }
        onNodeWithText("Calls of one").assertIsDisplayed()

        act { closeCalls() }
        onNodeWithText("Open chat Amy").assertIsDisplayed()
        assertEquals(true, chatStarted)
    }

    @Test
    fun `one contact's page takes the place of another's`() = shellTest(1000) {
        act { openCalls() }
        act { openCallsOf("one") }
        act { openCallsOf("two") }

        act { popBackStack() }

        onNodeWithText("No calls chosen").assertIsDisplayed()
    }

    @Test
    fun `a narrow window shows the list of the section until a contact is chosen`() = shellTest(600) {
        act { openCalls() }
        onNodeWithText("The list").assertIsDisplayed()

        act { openCallsOf("one") }
        onNodeWithText("Calls of one, alone").assertIsDisplayed()
        onNodeWithText("The list").assertDoesNotExist()

        act { popBackStack() }
        onNodeWithText("The list").assertIsDisplayed()
    }

    @Test
    fun `the calls close a viewer, which would go on playing below them`() = shellTest(1000) {
        act { openInPane("chat/Amy") }
        act { navigate(Destinations.ATTACHMENT_VIEWER_ROUTE) }

        act { openCalls() }
        assertFalse(navigation.holds(Destinations.ATTACHMENT_VIEWER_ROUTE))

        act { openSection(BottomNavItem.CHATS) }
        onNodeWithText("Open chat Amy").assertIsDisplayed()
    }

    @Test
    fun `a chat that is deleted below the calls leaves the open contact on the screen`() = shellTest(1000) {
        act { openInPane("chat/Amy") }
        act { openCalls() }
        act { openCallsOf("one") }

        act { popInPane("chat/Amy", inclusive = true) }

        onNodeWithText("Calls of one").assertIsDisplayed()
        assertFalse(navigation.holds("chat/Amy"))
    }

    @Test
    fun `opening the chat that lies below the calls shows that same chat`() = shellTest(1000) {
        act { openInPane("chat/Amy") }
        val chat = navigation.currentBackStackEntry?.id
        act { openCalls() }
        act { openCallsOf("one") }

        act { openInPane("chat/Amy") }

        assertEquals(chat, navigation.currentBackStackEntry?.id)
    }

    @Test
    fun `the rail shows its sections and names the one that is open`() = shellTest(1000) {
        act { openInPane("chat/Amy") }
        assertEquals(BottomNavItem.CHATS, navigation.section())

        act { openSection(BottomNavItem.CALLS) }
        assertEquals(BottomNavItem.CALLS, navigation.section())

        act { openSection(BottomNavItem.CHATS) }
        assertEquals(BottomNavItem.CHATS, navigation.section())
        onNodeWithText("Open chat Amy").assertIsDisplayed()

        act { openSection(BottomNavItem.SETTINGS) }
        assertEquals(BottomNavItem.SETTINGS, navigation.section())

        act { openSection(BottomNavItem.CHATS) }
        assertEquals(PANE_EMPTY, navigation.currentDestination?.route)
    }

    @Test
    fun `the calls take the place of Settings`() = shellTest(1000) {
        act { openInPane(SETTINGS_PANE) }

        act { openCalls() }

        assertFalse(navigation.holds(SETTINGS_PANE))
    }
}
