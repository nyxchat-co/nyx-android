package com.nyx.nyxchat.ui.attachmentviewer

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The chat's one attempt at what the viewer asked for: it never leaves the request behind. */
@OptIn(ExperimentalCoroutinesApi::class)
class ViewerChatRequestsTest {

    private val requests = ViewerChatRequests()
    private val reply = ViewerChatRequest("c1", "m1", ViewerChatAction.REPLY)
    private val started = mutableListOf<String>()

    @Test
    fun `should take a reply it cannot start, so it does not fire in a later visit`() = runTest {
        requests.post(reply)

        requests.serve(reply, jumpTo = {}, messageHeld = { true }, canReply = { false }, startReply = { started += it })

        assertNull(requests.pending.value)
        assertEquals(emptyList<String>(), started)
    }

    @Test
    fun `should jump to the message first and then start the reply`() = runTest {
        val jumps = mutableListOf<String>()
        requests.post(reply)

        requests.serve(reply, jumpTo = { jumps += it }, messageHeld = { true }, canReply = { true }, startReply = { started += it })

        assertEquals(listOf("m1"), jumps)
        assertEquals(listOf("m1"), started)
        assertNull(requests.pending.value)
    }

    @Test
    fun `should take the request when the chat leaves while it waits for the message`() = runTest {
        requests.post(reply)

        val attempt = launch {
            requests.serve(reply, jumpTo = {}, messageHeld = { awaitCancellation() }, canReply = { true }, startReply = { started += it })
        }
        runCurrent()
        attempt.cancel()
        advanceUntilIdle()

        assertNull(requests.pending.value)
        assertEquals(emptyList<String>(), started)
    }
}
