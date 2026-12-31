package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.launch
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ScrollbarOverlayTest {
    private fun ComposeUiTest.listOf(rows: Int, onFirstFrame: suspend (LazyListState) -> Unit = {}) {
        setContent {
            MyApplicationTheme {
                val state = rememberLazyListState()
                val scope = rememberCoroutineScope()
                androidx.compose.runtime.LaunchedEffect(Unit) { scope.launch { onFirstFrame(state) } }
                ScrollbarOverlay(state, Modifier.height(200.dp).testTag(LIST_TAG)) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) { items((0 until rows).toList()) { Text("row $it") } }
                }
            }
        }
    }

    @Test
    fun `the bar is hidden while the list rests`() = runComposeUiTest {
        listOf(rows = 100)
        onNodeWithTag(SCROLLBAR_TAG).assertDoesNotExist()
    }

    @Test
    fun `the bar shows while the pointer is over the list and fades out after it leaves`() = runComposeUiTest {
        listOf(rows = 100)
        onNodeWithTag(LIST_TAG).performMouseInput { moveTo(center) }
        waitForIdle()
        onNodeWithTag(SCROLLBAR_TAG).assertExists()
        onNodeWithTag(LIST_TAG).performMouseInput { moveTo(center.copy(x = -50f)) }
        mainClock.advanceTimeBy(2_000)
        onNodeWithTag(SCROLLBAR_TAG).assertDoesNotExist()
    }

    @Test
    fun `the bar shows while the list scrolls`() = runComposeUiTest {
        mainClock.autoAdvance = false
        listOf(rows = 100) { it.animateScrollToItem(60) }
        mainClock.advanceTimeBy(100)
        onNodeWithTag(SCROLLBAR_TAG).assertExists()
    }

    @Test
    fun `a list that fits shows no bar even under the pointer`() = runComposeUiTest {
        listOf(rows = 3)
        onNodeWithTag(LIST_TAG).performMouseInput { moveTo(center) }
        waitForIdle()
        onNodeWithTag(SCROLLBAR_TAG).assertDoesNotExist()
    }

    @Test
    fun `the bar stays thin over a list that fills its place`() = runComposeUiTest {
        setContent {
            MyApplicationTheme {
                val state = rememberLazyListState()
                Box(Modifier.size(300.dp, 200.dp)) {
                    ScrollbarOverlay(state, Modifier.fillMaxSize().testTag(LIST_TAG)) {
                        LazyColumn(state = state) { items((0 until 100).toList()) { Text("row $it") } }
                    }
                }
            }
        }
        onNodeWithTag(LIST_TAG).performMouseInput { moveTo(center) }
        waitForIdle()
        onNodeWithTag(SCROLLBAR_TAG).assertWidthIsEqualTo(6.dp).assertLeftPositionInRootIsEqualTo(294.dp)
    }

    private companion object {
        const val LIST_TAG = "list"
    }
}
