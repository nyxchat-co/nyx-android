package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.whistle.MailboxLinks
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class MailboxCallHoldsTest {
    private val links: MailboxLinks = mock()
    private val holds = MailboxCallHolds(dagger.Lazy { links })

    @Test
    fun `an empty set never touches the links`() = runTest {
        holds.follow(emptySet())
        verifyNoInteractions(links)
    }

    @Test
    fun `a promoted call pins the new link and releases the old one`() = runTest {
        whenever(links.owns("box-a")).thenReturn(true)
        whenever(links.owns("box-b")).thenReturn(true)
        holds.follow(setOf("box-a"))
        holds.follow(setOf("box-a", "box-b"))
        verify(links).pinForCall("box-b")
        verify(links, never()).unpinForCall("box-a")

        holds.follow(setOf("box-b"))
        verify(links).unpinForCall("box-a")
        holds.follow(emptySet())
        verify(links).unpinForCall("box-b")
    }

    @Test
    fun `a DID the registry does not know as a mailbox is never pinned`() = runTest {
        whenever(links.owns("main")).thenReturn(false)
        holds.follow(setOf("main"))
        verify(links, never()).pinForCall("main")
    }
}
