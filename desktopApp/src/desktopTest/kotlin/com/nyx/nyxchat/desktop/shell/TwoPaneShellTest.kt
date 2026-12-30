package com.nyx.nyxchat.desktop.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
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
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class TwoPaneShellTest {
    private val chats = listOf("Amy", "Boris")
    private val commands = ShellCommands()

    @Before
    fun mainRunsInline() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun mainRestored() = Dispatchers.resetMain()

    private companion object {
        const val LIST = "list"
        const val STRIPS = "strips"
        const val RAIL = 80
        const val STRIP = 38
    }

    /** Composes the shell in a window [width] dp wide and takes it down before the test ends, so the navigation entries are destroyed in order. */
    private fun shellTest(width: Int, direction: LayoutDirection = LayoutDirection.Ltr, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        var shown by mutableStateOf(true)
        setContent {
            if (shown) {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        Box(Modifier.width(width.dp).height(600.dp)) {
                            TwoPaneShell(
                                list = { open ->
                                    Column(Modifier.fillMaxWidth().testTag(LIST)) {
                                        chats.forEach { Text(it, Modifier.clickable { open("chat/$it") }) }
                                        Text("Picture", Modifier.clickable { open(Destinations.attachmentViewerRoute("chat", "item", fromChat = true)) })
                                    }
                                },
                                pane = {
                                    chats.forEach { name -> composable("chat/$name") { Text("Open chat $name") } }
                                    composable(Destinations.ATTACHMENT_VIEWER_ROUTE) { Text("Viewer") }
                                },
                                showList = commands.showList,
                                rail = { Box(Modifier.width(RAIL.dp).fillMaxHeight()) },
                                banners = { Box(Modifier.fillMaxWidth().height(STRIP.dp).testTag(STRIPS)) },
                            )
                        }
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
    fun `the strips stand beside the rail, over the list and the open screen`() = shellTest(1000) {
        val strips = onNodeWithTag(STRIPS).getUnclippedBoundsInRoot()

        assertEquals(RAIL.dp, strips.left)
        assertEquals(1000.dp, strips.right)
        assertEquals(STRIP.dp, onNodeWithTag(LIST).getUnclippedBoundsInRoot().top)
    }

    @Test
    fun `written from the right, the divider dragged left widens the list`() = shellTest(1000, LayoutDirection.Rtl) {
        val before = onNodeWithTag(LIST).getUnclippedBoundsInRoot()

        // The divider's place to hold it by is just past the list, towards the open screen
        onRoot().performMouseInput {
            moveTo(Offset((before.left - 1.dp).toPx(), 300.dp.toPx()))
            press()
            moveBy(Offset(-60.dp.toPx(), 0f))
            release()
        }
        waitForIdle()

        val after = onNodeWithTag(LIST).getUnclippedBoundsInRoot()
        assertTrue(after.width > before.width, "the list went from ${before.width} to ${after.width}")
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
        onNodeWithTag(STRIPS).assertDoesNotExist()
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
