package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.repository.canSendFrom
import com.nyx.nyxchat.domain.websocket.model.AckResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** A phone with only mailboxes: the main socket is down for good, and a mailbox DID still sends. */
class WebSocketRepositoryImplMailboxTest {

    private val manager: WebSocketManager = mock()
    private val links: MailboxLinks = mock()

    private suspend fun repository(mainUp: Boolean): WebSocketRepositoryImpl {
        whenever(manager.isConnected).thenReturn(MutableStateFlow(mainUp))
        whenever(links.owns(MAILBOX)).thenReturn(true)
        whenever(links.owns(MAIN)).thenReturn(false)
        whenever(links.hasAny()).thenReturn(true)
        return WebSocketRepositoryImpl(manager, dagger.Lazy { links })
    }

    @Test
    fun `with the main socket down a mailbox did can send and a main did cannot`() = runTest {
        val repository = repository(mainUp = false)

        assertTrue(repository.canSendFrom(MAILBOX))
        assertFalse(repository.canSendFrom(MAIN))
        assertTrue(repository.canSendFrom(null))
    }

    @Test
    fun `with the main socket up every did can send`() = runTest {
        assertTrue(repository(mainUp = true).canSendFrom(MAIN))
    }

    @Test
    fun `a group fan-out from a mailbox did goes frame by frame on that mailbox's link and never on the main socket`() = runTest {
        val repository = repository(mainUp = true)
        val frames = listOf("a", "b", "c").map { RoutedFrame(frame = it, ackId = it, via = MAILBOX) }
        whenever(links.sendVia(eq(MAILBOX), any(), any())).thenReturn(AckResult.Acked)

        frames.forEach { repository.sendRouted(it) }

        verify(links, times(3)).sendVia(eq(MAILBOX), any(), any())
        verify(manager, never()).sendRouted(any(), any())
    }

    private companion object {
        const val MAILBOX = "did:peer:2.Ez6LSmailbox"
        const val MAIN = "did:peer:2.Ez6LSmain"
    }
}
