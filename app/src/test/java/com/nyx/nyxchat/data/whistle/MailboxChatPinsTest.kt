package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.wake.MailboxScheduler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.InOrder
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class MailboxChatPinsTest {
    private val registry: MailboxRegistry = mock()
    private val links: MailboxLinks = mock()
    private val scheduler: MailboxScheduler = mock()

    @Test
    fun `a chat on screen pins its mailbox, and closing it unpins that mailbox`() = runTest {
        whenever(registry.forConversation(CONVERSATION)).thenReturn(MailboxEntity(did = BOX, conversation = CONVERSATION, wakeKey = "k", state = "ACTIVE"))
        val pins = MailboxChatPins(registry, links, scheduler, backgroundScope)

        pins.pin(CONVERSATION)
        runCurrent()
        pins.unpin(CONVERSATION)
        runCurrent()

        val order: InOrder = inOrder(links, scheduler)
        order.verify(links).pin(BOX)
        order.verify(scheduler).pin(BOX)
        order.verify(links).unpin(BOX)
        order.verify(scheduler).unpin(BOX)
    }

    @Test
    fun `a chat with no mailbox pins nothing`() = runTest {
        whenever(registry.forConversation(CONVERSATION)).thenReturn(null)
        val pins = MailboxChatPins(registry, links, scheduler, backgroundScope)

        pins.pin(CONVERSATION)
        runCurrent()

        verify(links, never()).pin(org.mockito.kotlin.any())
    }

    private companion object {
        const val BOX = "did:peer:2.EzMailboxA"
        const val CONVERSATION = "conversation-1"
    }
}
