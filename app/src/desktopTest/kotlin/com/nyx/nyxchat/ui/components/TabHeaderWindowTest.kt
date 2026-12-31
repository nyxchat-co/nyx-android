package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class TabHeaderWindowTest {
    @Test
    fun `in a window the title keeps its size above what scrolls`() = runComposeUiTest {
        val list = LazyListState()
        setContent {
            MyApplicationTheme {
                val header = rememberTabHeaderState { list.offsetFromTop() }
                TabScaffold(state = header, header = { TabHeader("Settings", header) }) {
                    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = header.contentPadding()) {
                        items(60) { Text("row $it", Modifier.fillMaxWidth().height(50.dp)) }
                    }
                }
            }
        }
        val large = onNodeWithText("Settings").getUnclippedBoundsInRoot()
        assertEquals(88.dp, onNodeWithText("row 0").getUnclippedBoundsInRoot().top)

        runOnIdle { list.dispatchRawDelta(200f) }
        waitForIdle()

        assertEquals(large, onNodeWithText("Settings").getUnclippedBoundsInRoot())
        assertTrue(list.firstVisibleItemIndex > 0)
    }
}
