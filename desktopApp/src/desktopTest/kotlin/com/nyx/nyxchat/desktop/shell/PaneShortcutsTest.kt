package com.nyx.nyxchat.desktop.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.platform.BackHandlers
import com.nyx.nyxchat.ui.platform.EscapeHandler
import com.nyx.nyxchat.ui.platform.OpenableChat
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import kotlin.test.Test
import kotlin.test.assertFalse

/** The shortcuts of the window working on the two panes: jumping to a chat, stepping between chats and closing what is open. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class PaneShortcutsTest {
    private val chats = listOf("Amy", "Boris", "Cleo")
    private val order = ChatOrder()
    private val commands = ShellCommands()

    @Before
    fun mainRunsInline() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun mainRestored() = Dispatchers.resetMain()

    private fun shortcutWindow(width: Int = 1000, body: ComposeUiTest.(NavHostController) -> Unit) = runComposeUiTest {
        overlayOpen = true
        editOpen = false
        searchOpen = false
        var shown by mutableStateOf(true)
        lateinit var navigation: NavHostController
        setContent {
            if (shown) {
                MyApplicationTheme {
                    navigation = rememberNavController()
                    Box(
                        Modifier
                            .testTag(WINDOW)
                            .width(width.dp)
                            .height(600.dp)
                            .onPreviewKeyEvent { event ->
                                handleShortcut(event, mac = false) { command ->
                                    when (command) {
                                        is ShortcutCommand.JumpToChat -> order.jump(command.position)
                                        ShortcutCommand.PreviousChat -> order.step(openChat(navigation), -1)
                                        ShortcutCommand.NextChat -> order.step(openChat(navigation), 1)
                                        else -> Unit
                                    }
                                }
                            }
                            .onEscape { BackHandlers.dispatch() || navigation.popBackStack(PANE_EMPTY, inclusive = false) }
                            .focusable(),
                    ) {
                        TwoPaneShell(
                            list = { open ->
                                order.show(chats.map { name -> OpenableChat(name) { open("chat/$name") } })
                                EscapeHandler(enabled = searchOpen) { searchOpen = false }
                                Column { chats.forEach { Text(it, Modifier.clickable { open("chat/$it") }) } }
                            },
                            pane = {
                                chats.forEach { name ->
                                    composable("chat/$name") {
                                        Text("Open chat $name")
                                        if (name == "Cleo") BackHandler(enabled = overlayOpen) { overlayOpen = false }
                                        if (name == "Cleo") EscapeHandler(enabled = editOpen) { editOpen = false }
                                    }
                                }
                            },
                            paneNavigation = navigation,
                            showList = commands.showList,
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag(WINDOW).requestFocus()
        body(navigation)
        shown = false
        waitForIdle()
    }

    private var overlayOpen by mutableStateOf(true)
    private var editOpen by mutableStateOf(false)
    private var searchOpen by mutableStateOf(false)

    private fun openChat(navigation: NavHostController) = navigation.currentDestination?.route?.removePrefix("chat/")

    private fun ComposeUiTest.press(key: Key, vararg held: Held) {
        onNodeWithTag(WINDOW).press(key, *held)
        waitForIdle()
    }

    @Test
    fun `Ctrl and a number opens the chat at that place in the right pane beside the list`() = shortcutWindow {
        press(Key.Two, Held.CTRL)

        onNodeWithText("Open chat Boris").assertIsDisplayed()
        onNodeWithText("Amy").assertIsDisplayed()
    }

    @Test
    fun `Alt and Down opens the next chat and Alt and Up the previous one`() = shortcutWindow {
        press(Key.One, Held.CTRL)
        press(Key.DirectionDown, Held.ALT)
        onNodeWithText("Open chat Boris").assertIsDisplayed()

        press(Key.DirectionDown, Held.ALT)
        onNodeWithText("Open chat Cleo").assertIsDisplayed()

        press(Key.DirectionUp, Held.ALT)
        onNodeWithText("Open chat Boris").assertIsDisplayed()
    }

    @Test
    fun `Escape closes the open chat and leaves the list`() = shortcutWindow {
        press(Key.One, Held.CTRL)
        onNodeWithText("Open chat Amy").assertIsDisplayed()

        press(Key.Escape)

        onNodeWithText("Open chat Amy").assertDoesNotExist()
        onNodeWithText("Amy").assertIsDisplayed()
    }

    @Test
    fun `Escape closes the topmost overlay of a chat before the chat`() = shortcutWindow {
        press(Key.Three, Held.CTRL)

        press(Key.Escape)
        assertFalse(overlayOpen)
        onNodeWithText("Open chat Cleo").assertIsDisplayed()

        press(Key.Escape)
        onNodeWithText("Open chat Cleo").assertDoesNotExist()
    }

    @Test
    fun `Escape cancels an open edit and keeps the chat`() = shortcutWindow {
        press(Key.Three, Held.CTRL)
        overlayOpen = false
        editOpen = true
        waitForIdle()

        press(Key.Escape)
        assertFalse(editOpen)
        onNodeWithText("Open chat Cleo").assertIsDisplayed()

        press(Key.Escape)
        onNodeWithText("Open chat Cleo").assertDoesNotExist()
    }

    @Test
    fun `Escape closes the chat list search before the open chat`() = shortcutWindow {
        press(Key.Two, Held.CTRL)
        searchOpen = true
        waitForIdle()

        press(Key.Escape)
        assertFalse(searchOpen)
        onNodeWithText("Open chat Boris").assertIsDisplayed()

        press(Key.Escape)
        onNodeWithText("Open chat Boris").assertDoesNotExist()
    }

    @Test
    fun `a narrow window shows the opened chat alone and Escape brings the list back`() = shortcutWindow(width = 500) {
        press(Key.Two, Held.CTRL)
        onNodeWithText("Open chat Boris").assertIsDisplayed()
        onNodeWithText("Amy").assertDoesNotExist()

        press(Key.Escape)
        onNodeWithText("Amy").assertIsDisplayed()
    }

    private companion object {
        const val WINDOW = "window"
    }
}
