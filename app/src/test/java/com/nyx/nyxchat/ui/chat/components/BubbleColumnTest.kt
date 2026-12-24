package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The quote of a reply is as wide as its bubble, and the bubble no wider than its content needs. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "mdpi")
class BubbleColumnTest {

    @Test
    fun `should widen a short quote to the text, and the bubble to a long quote up to its limit`() {
        // quote, text -> bubble and quote width, in a bubble of at most 200
        val cases = mapOf(
            (40 to 120) to 120,
            (150 to 60) to 150,
            (500 to 60) to 200,
        )
        cases.forEach { (widths, expected) ->
            assertEquals("$widths", expected to expected, measure(quote = widths.first.dp, text = widths.second.dp))
        }
    }

    /** The width of the bubble and of the quote in it. */
    private fun measure(quote: Dp, text: Dp): Pair<Int, Int> {
        var bubbleWidth = 0
        var quoteWidth = 0
        ComposeSemanticsHost {
            Box {
                BubbleColumn(
                    modifier = Modifier.widthIn(max = 200.dp).onSizeChanged { bubbleWidth = it.width },
                    horizontalAlignment = Alignment.End,
                ) {
                    Box(Modifier.bubbleWide().onSizeChanged { quoteWidth = it.width }) { Box(Modifier.width(quote).height(20.dp)) }
                    Box(Modifier.width(text).height(20.dp))
                }
            }
        }.use { }
        return bubbleWidth to quoteWidth
    }
}
