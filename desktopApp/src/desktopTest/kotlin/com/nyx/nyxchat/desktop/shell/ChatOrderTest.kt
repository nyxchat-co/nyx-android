package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.ui.platform.OpenableChat
import kotlin.test.Test
import kotlin.test.assertEquals

class ChatOrderTest {
    private val opened = mutableListOf<String>()
    private val order = ChatOrder().apply {
        show(listOf("a", "b", "c").map { id -> OpenableChat(id) { opened += id } })
    }

    @Test
    fun `a position opens the chat at that place, counted from one`() {
        order.jump(1)
        order.jump(3)

        assertEquals(listOf("a", "c"), opened)
    }

    @Test
    fun `a position past the list opens nothing`() {
        order.jump(9)
        order.jump(0)

        assertEquals(emptyList(), opened)
    }

    @Test
    fun `stepping moves from the open chat and stops at the ends`() {
        order.step(open = "b", offset = 1)
        order.step(open = "b", offset = -1)
        order.step(open = "c", offset = 1)
        order.step(open = "a", offset = -1)

        assertEquals(listOf("c", "a"), opened)
    }

    @Test
    fun `with no chat open Down opens the first and Up the last`() {
        order.step(open = null, offset = 1)
        order.step(open = null, offset = -1)

        assertEquals(listOf("a", "c"), opened)
    }

    @Test
    fun `the list that is shown last is the one that counts`() {
        order.show(listOf(OpenableChat("z") { opened += "z" }))
        order.jump(1)
        order.jump(2)

        assertEquals(listOf("z"), opened)
    }
}
