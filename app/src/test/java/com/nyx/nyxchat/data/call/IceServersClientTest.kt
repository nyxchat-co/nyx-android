package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IceServersClientTest {

    private val control: MediatorControlClient = mock()
    private val links: MailboxLinks = mock()
    private val client = IceServersClient(control, dagger.Lazy { links })

    @Test
    fun `a request from a DID that may be a mailbox never goes on the main socket`() = runTest {
        whenever(links.owns(OWN)).thenReturn(false)
        whenever(links.mustStayOffMain(OWN)).thenReturn(true)
        whenever(links.request(any(), any(), any(), any(), any())).thenReturn(ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), 0))

        val result = client.request(OWN)

        assertTrue(result is GrantResult.Refused)
        verify(control, never()).request(any(), any(), any(), any(), anyOrNull(), any())
    }

    private companion object {
        const val OWN = "did:peer:2.Ez6LSown"
    }
}
