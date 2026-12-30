package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.model.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ChatRowArrivalMotionTest {
    private fun row(id: String) = ChatRow.MessageRow(id = id, senderId = "s", content = id, time = "t", status = MessageStatus.SENT, isOwn = false, startsRun = true)

    @Test
    fun `a row that arrives starts unseen and ends drawn in full`() = runComposeUiTest {
        mainClock.autoAdvance = false
        var rows by mutableStateOf(listOf(row("a")))
        lateinit var arrivals: RowArrivals
        val drawn = mutableListOf<Float>()
        setContent {
            val state = rememberLazyListState()
            arrivals = rememberRowArrivals(rows, state)
            LazyColumn(Modifier.height(200.dp), state = state, reverseLayout = true) {
                items(rows, key = { it.key }) { row ->
                    val progress = arrivals.progressOf(row.key)
                    // Outside the layer, which may skip its content while it is fully clear
                    Text(row.key, Modifier.drawBehind { progress?.let { drawn += it.value } }.arriving(progress))
                }
            }
        }
        mainClock.advanceTimeByFrame()

        runOnUiThread { rows = listOf(row("b")) + rows }
        mainClock.advanceTimeByFrame()
        assertEquals(0f, drawn.first(), 0f)

        mainClock.advanceTimeBy(300)
        assertNull(arrivals.progressOf("msg_b"))
        assertEquals(1f, drawn.last(), 0f)
    }
}
