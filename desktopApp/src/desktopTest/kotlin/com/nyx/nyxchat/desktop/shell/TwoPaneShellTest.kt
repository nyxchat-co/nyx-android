package com.nyx.nyxchat.desktop.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.composable
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class TwoPaneShellTest {
    private val chats = listOf("Amy", "Boris")
    private val commands = ShellCommands()

    @Before
    fun mainRunsInline() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun mainRestored() = Dispatchers.resetMain()

    /** Composes the shell in a window [width] dp wide and takes it down before the test ends, so the navigation entries are destroyed in order. */
    private fun shellTest(width: Int, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        var shown by mutableStateOf(true)
        setContent {
            if (shown) {
                MyApplicationTheme {
                    Box(Modifier.width(width.dp).height(600.dp)) {
                        TwoPaneShell(
                            list = { open ->
                                Column {
                                    chats.forEach { Text(it, Modifier.clickable { open("chat/$it") }) }
                                    Text("Picture", Modifier.clickable { open(Destinations.attachmentViewerRoute("chat", "item", fromChat = true)) })
                                }
                            },
                            pane = {
                                chats.forEach { name -> composable("chat/$name") { Text("Open chat $name") } }
                                composable(Destinations.ATTACHMENT_VIEWER_ROUTE) { Text("Viewer") }
                            },
                            showList = commands.showList,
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

    @Test
    fun `wide window shows the list and an empty right pane`() = shellTest(1000) {
        onNodeWithText("Amy").assertIsDisplayed()
        onNodeWithText("Boris").assertIsDisplayed()
        onNodeWithText("Open chat Amy").assertDoesNotExist()
    }

    @Test
    fun `selecting a conversation opens it in the right pane beside the list`() = shellTest(1000) {
        onNodeWithText("Boris").performClick()
        waitForIdle()

        onNodeWithText("Open chat Boris").assertIsDisplayed()
        onNodeWithText("Amy").assertIsDisplayed()
    }

    @Test
    fun `selecting another conversation replaces the one open`() = shellTest(1000) {
        onNodeWithText("Amy").performClick()
        waitForIdle()
        onNodeWithText("Boris").performClick()
        waitForIdle()

        onNodeWithText("Open chat Boris").assertIsDisplayed()
        onNodeWithText("Open chat Amy").assertDoesNotExist()
    }

    @Test
    fun `narrow window shows only the list until a conversation is opened`() = shellTest(600) {
        onNodeWithText("Amy").assertIsDisplayed()

        onNodeWithText("Amy").performClick()
        waitForIdle()

        onNodeWithText("Open chat Amy").assertIsDisplayed()
        onNodeWithText("Boris").assertDoesNotExist()
    }

    @Test
    fun `the viewer covers the whole window`() = shellTest(1000) {
        onNodeWithText("Picture").performClick()
        waitForIdle()

        onNodeWithText("Viewer").assertIsDisplayed()
        onNodeWithText("Amy").assertDoesNotExist()
    }

    @Test
    fun `a request for the list in a narrow window returns from the open chat`() = shellTest(600) {
        onNodeWithText("Amy").performClick()
        waitForIdle()

        commands.requestList()
        waitForIdle()

        onNodeWithText("Boris").assertIsDisplayed()
        onNodeWithText("Open chat Amy").assertDoesNotExist()
    }
}
