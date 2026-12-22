package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.prekey.InviteKeyDirectory
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.whistle.MailboxUnavailableException
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class MailboxLinkTransportTest {

    private val navia = mock<NaviaRepository>()
    private val advertiser = mock<MediatorAuthAdvertiser>()
    private val receiveDids = mock<ReceiveDidFactory> { on { usesMailboxes() } doReturn true }
    private val ratchet = mock<RatchetService>()
    private val settle = mock<MainSocketSettler>()
    private val mediatorDids = mock<MediatorDidRepository>()

    private val transport = NaviaLinkTransport(
        navia,
        MediatorOriginConfig("https://mediator.test"),
        advertiser,
        mock<InviteKeyDirectory>(),
        mock<ControlWire>(),
        mediatorDids,
        dagger.Lazy { ratchet },
        receiveDids,
        dagger.Lazy { settle },
    )

    @Test
    fun `at Maximum the link DID and a chat's device DID are mailboxes the factory makes, never advertised`() = runTest {
        whenever(receiveDids.create(any(), any(), anyOrNull(), anyOrNull())).thenReturn("did:mb:one", "did:mb:two")

        assertEquals("did:mb:one", transport.mintLinkDid())
        assertEquals("did:mb:two", transport.mintDeviceDid("c1"))

        verify(receiveDids).create(any(), any(), org.mockito.kotlin.isNull(), org.mockito.kotlin.isNull())
        verify(receiveDids).create(any(), any(), org.mockito.kotlin.eq("c1"), org.mockito.kotlin.isNull())
        verifyNoInteractions(advertiser, navia, settle)
    }

    @Test
    fun `below Maximum the main socket is up before the link DID is advertised`() = runTest {
        whenever(receiveDids.usesMailboxes()).thenReturn(false)
        whenever(mediatorDids.getOrCreateOwnMediatorDid()).thenReturn("did:peer:own")
        whenever(navia.generateDID(any(), any())).thenReturn(Result.Success("did:peer:link"))
        whenever(advertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))

        assertEquals("did:peer:link", transport.mintLinkDid())

        inOrder(settle, advertiser) {
            verify(settle).bringUp()
            verify(advertiser).advertise(any(), any(), any())
        }
    }

    @Test
    fun `a mailbox that cannot be prepared mints no device DID`() = runTest {
        whenever(receiveDids.create(any(), any(), anyOrNull(), anyOrNull())).thenAnswer { throw MailboxUnavailableException() }

        assertNull(transport.mintDeviceDid("c1"))
    }

    @Test
    fun `retiring a link pair at Maximum discards the mailbox instead of advertising it closed`() = runTest {
        transport.retire("did:mb:one", "did:peer:theirs")

        verify(receiveDids).discard("did:mb:one")
        verify(advertiser, never()).advertiseLater(any())
    }
}
