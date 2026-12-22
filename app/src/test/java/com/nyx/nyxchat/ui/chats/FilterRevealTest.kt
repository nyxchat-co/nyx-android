package com.nyx.nyxchat.ui.chats

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** How the filter row of the chat list follows the finger and settles; the row is 100 px high. */
class FilterRevealTest {

    private class Case(val name: String, val start: Float, val locked: Boolean = false, val act: suspend FilterReveal.() -> Unit, val expected: Float)

    private val drag = NestedScrollSource.UserInput
    private val fling = NestedScrollSource.SideEffect

    private val cases = listOf(
        Case("a drag down at the top pulls the row in by the finger", 0f, act = { onPostScroll(Offset.Zero, Offset(0f, 40f), drag) }, expected = 0.4f),
        Case("a drag past the full row stops at open", 0.8f, act = { onPostScroll(Offset.Zero, Offset(0f, 150f), drag) }, expected = 1f),
        Case("a fling that reaches the top leaves the row hidden", 0f, act = { onPostScroll(Offset.Zero, Offset(0f, 40f), fling) }, expected = 0f),
        Case("a drag up hides the open row by the finger", 1f, act = { onPreScroll(Offset(0f, -30f), drag) }, expected = 0.7f),
        Case("a drag up past the row stops at hidden", 0.2f, act = { onPreScroll(Offset(0f, -80f), drag) }, expected = 0f),
        Case("a locked row ignores a drag down", 0f, locked = true, act = { onPostScroll(Offset.Zero, Offset(0f, 40f), drag) }, expected = 0f),
        Case("a locked row ignores a drag up", 1f, locked = true, act = { onPreScroll(Offset(0f, -40f), drag) }, expected = 1f),
        Case("past half settles open", 0.6f, act = { onPreFling(Velocity.Zero) }, expected = 1f),
        Case("exactly half settles closed", 0.5f, act = { onPreFling(Velocity.Zero) }, expected = 0f),
        Case("below half settles closed", 0.4f, act = { onPreFling(Velocity.Zero) }, expected = 0f),
        Case("a flick up settles closed", 0.8f, act = { onPreFling(Velocity(0f, -1000f)) }, expected = 0f),
        Case("a locked row does not settle", 0.4f, locked = true, act = { onPreFling(Velocity.Zero) }, expected = 0.4f),
    )

    @Test
    fun `the row follows the drag and settles`() = runBlocking {
        cases.forEach { case ->
            val reveal = FilterReveal(case.start).apply {
                rowHeight = 100
                locked = case.locked
                animated = false
            }
            case.act(reveal)
            assertEquals(case.name, case.expected, reveal.fraction, 0.001f)
        }
    }

    @Test
    fun `the drag takes only the pixels the row moved`() {
        val reveal = FilterReveal(0.8f).apply { rowHeight = 100 }
        assertEquals(20f, reveal.onPostScroll(Offset.Zero, Offset(0f, 150f), drag).y, 0.001f)
    }

    @Test
    fun `a row that is not measured yet takes no drag`() {
        val reveal = FilterReveal()
        assertEquals(0f, reveal.onPostScroll(Offset.Zero, Offset(0f, 40f), drag).y, 0.001f)
        assertEquals(0f, reveal.fraction, 0f)
    }
}
