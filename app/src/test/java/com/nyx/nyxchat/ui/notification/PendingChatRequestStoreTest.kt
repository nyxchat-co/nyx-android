package com.nyx.nyxchat.ui.notification

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** A parked notification tap reaches its opener, which is not cancelled by its own claim while it looks the chat up. */
class PendingChatRequestStoreTest {

    @Test
    fun `an opener that suspends after the claim still opens the chat, for a chat tap and a New message tap`() = runTest {
        val store = PendingChatRequestStore { 0L }
        val opened = mutableListOf<String>()
        val serving = launch {
            store.serve(
                openChat = { chat ->
                    delay(100)
                    opened += chat
                },
                openUnread = {
                    delay(100)
                    opened += "unread"
                },
            )
        }

        store.offer("chat-1")
        advanceUntilIdle()
        store.offerUnread()
        advanceUntilIdle()

        assertEquals(listOf("chat-1", "unread"), opened)
        serving.cancel()
    }
}
