package com.nyx.nyxchat.ui.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallSelectionTest {

    @Test
    fun `should enter selection on the first pick and leave it when the last one is dropped`() {
        val idle = CallSelection()
        assertFalse(idle.isSelecting)

        val one = idle.toggle("a")
        assertTrue(one.isSelecting)
        assertEquals(setOf("a"), one.ids)

        assertFalse(one.toggle("a").isSelecting)
    }

    @Test
    fun `should toggle each call on its own`() {
        val picked = CallSelection().toggle("a").toggle("b").toggle("a")

        assertEquals(setOf("b"), picked.ids)
    }

    @Test
    fun `should drop the picked calls that left the log and end when none is left`() {
        val picked = CallSelection().toggle("a").toggle("b")

        assertEquals(setOf("b"), picked.keeping(setOf("b", "c")).ids)
        assertFalse(picked.keeping(setOf("c")).isSelecting)
    }
}
