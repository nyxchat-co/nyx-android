package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.SpareInEntity
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.navia_core.DidCommMessage

/** The choke point: what leaves bare, what is sealed, and what a pack with no session does. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RatchetSealerTest {

    private val service: RatchetService = mock { onBlocking { recordsAsAdmin(any(), any()) } doReturn false }
    private val dao: DeviceDao = mock()
    private val sealer = RatchetSealer(dagger.Lazy { service }, DeviceDirectory(dao))

    private fun message(type: String) = DidCommMessage(id = "11111111-1111-4111-8111-111111111111", msgType = type, body = "\"hi\"", from = "did:a", to = listOf("did:b"), createdTime = null)

    @Test
    fun `only the copy to whom we record as a group's admin says so, as the shared vector spells it`() = runTest {
        val vector = JSONObject(checkNotNull(javaClass.getResourceAsStream("/group_handover_fixture.json")).use { String(it.readBytes(), Charsets.UTF_8) }).getJSONObject("inner_adm")
        whenever(service.recordsAsAdmin("did:a", "did:admin")).thenReturn(true)
        val sealed = mutableMapOf<String, ByteArray>()
        whenever(service.encrypt(any(), any(), any())).doSuspendableAnswer { call -> ByteArray(4).also { sealed[call.getArgument(1)] = call.getArgument(2) } }

        for (to in listOf("did:admin", "did:b")) sealer.seal(message(vector.getString("type")), "did:a", to)

        assertTrue(RatchetWire.parseInner(sealed.getValue("did:admin"))!!.adm)
        assertTrue("nothing is added for anybody else", !JSONObject(String(sealed.getValue("did:b"))).has("adm"))
        assertFalse(RatchetWire.parseInner(sealed.getValue("did:b"))!!.adm)
        val ours = JSONObject(String(RatchetWire.innerBytes(vector.getString("id"), vector.getString("type"), vector.getString("body"), vector.getLong("created_time"), adm = true)))
        assertEquals(vector.keys().asSequence().associateWith { vector.get(it).toString() }, ours.keys().asSequence().associateWith { ours.get(it).toString() })
    }

    @Test
    fun `the init and the whistle open go out bare`() = runTest {
        for (type in RatchetWire.BARE_SEND_TYPES) {
            val bare = message(type)
            assertSame(bare, sealer.seal(bare, "did:a", "did:b"))
        }
        verify(service, never()).encrypt(any(), any(), any())
    }

    @Test
    fun `nothing leaves a new mailbox that may not write yet, the bare init included`() = runTest {
        val waits: NewMailboxWait = mock { onBlocking { holdsSealing("did:a") } doReturn true }
        val silent = RatchetSealer(dagger.Lazy { service }, DeviceDirectory(dao), dagger.Lazy { waits })

        for (type in RatchetWire.BARE_SEND_TYPES + DidCommTypes.INVITE) {
            try {
                silent.seal(message(type), "did:a", "did:b")
                fail(type)
            } catch (e: RatchetNoSessionException) {
                // Kept queued, and nothing is asked of the peer
            }
        }
        assertTrue(silent.awaits("did:a", "did:b"))
        verify(service, never()).encrypt(any(), any(), any())
        verify(service, never()).requestReset(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `an INVITE goes through the ratchet and is not bare`() = runTest {
        assertTrue(DidCommTypes.INVITE !in RatchetWire.BARE_TYPES)
        assertTrue(DidCommTypes.INVITE !in RatchetWire.BARE_SEND_TYPES)
        verify(service, never()).encrypt(any(), any(), any())
    }

    @Test
    fun `no control frame is bare, so the profile and group-info frames ride the ratchet`() {
        for (type in listOf(DidCommTypes.PROFILE, DidCommTypes.GROUP_INFO)) {
            assertTrue(type !in RatchetWire.BARE_TYPES)
            assertTrue(type !in RatchetWire.BARE_SEND_TYPES)
        }
    }

    @Test
    fun `the thread rebind is bare in neither direction, and the sealer carries it as an inner message of the ratchet`() = runTest {
        val type = "https://didcomm.org/navia-whistle/2.0/thread-rebind"
        assertTrue(type !in RatchetWire.BARE_TYPES)
        assertTrue(type !in RatchetWire.BARE_SEND_TYPES)
        whenever(service.encrypt(eq("did:a"), eq("did:b"), any())).thenReturn("ciphertext".toByteArray())

        val sealed = sealer.seal(message(type), "did:a", "did:b")

        assertEquals(RatchetWire.TYPE_MSG, sealed.msgType)
    }

    @Test
    fun `the sealer hands a rebind of a peer to the service as it was given`() = runTest {
        val bundle = com.nyx.nyxchat.TEST_PEER_BUNDLE

        val alongside: suspend () -> Unit = {}

        sealer.rebindPeer("did:a", "did:old", "did:new", bundle, alongside)

        verify(service).rebindPeer("did:a", "did:old", "did:new", bundle, alongside)
    }

    @Test
    fun `every other type is carried as the body of an outer ratchet message under a fresh id`() = runTest {
        whenever(service.encrypt(eq("did:a"), eq("did:b"), any())).thenReturn("ciphertext".toByteArray())

        val sealed = sealer.seal(message("https://example.org/protocols/basic/1.0/message"), "did:a", "did:b")

        assertEquals(RatchetWire.TYPE_MSG, sealed.msgType)
        assertTrue(sealed.id != "11111111-1111-4111-8111-111111111111")
        assertEquals("ciphertext", String(RatchetWire.ctOf(sealed.body)!!))
        assertEquals("did:a", sealed.from)
        assertEquals(listOf("did:b"), sealed.to)
        // What the receiver files the message under travels inside the ciphertext, not outside it
        assertTrue(!sealed.body.contains("11111111"))
        JSONObject(sealed.body)
    }

    @Test
    fun `the time a resend names goes into the inner message, and a send that names none carries none`() = runTest {
        whenever(service.encrypt(any(), any(), any())).thenReturn("ciphertext".toByteArray())
        val type = "https://example.org/protocols/basic/1.0/message"

        sealer.seal(message(type), "did:a", "did:b", sentAt = 1_700_000_000_000L)
        sealer.seal(message(type), "did:a", "did:b")

        val inner = org.mockito.kotlin.argumentCaptor<ByteArray>()
        verify(service, org.mockito.kotlin.times(2)).encrypt(eq("did:a"), eq("did:b"), inner.capture())
        assertEquals(1_700_000_000_000L, RatchetWire.parseInner(inner.firstValue)!!.sentAt)
        assertEquals(null, RatchetWire.parseInner(inner.secondValue)!!.sentAt)
        // Its own time of sealing is there as ever
        assertTrue(RatchetWire.parseInner(inner.firstValue)!!.createdTime != null)
    }

    @Test
    fun `a pack with no session asks the peer for one and throws`() = runTest {
        whenever(service.encrypt(any(), any(), any())).thenAnswer { throw RatchetNoSessionException() }

        try {
            sealer.seal(message("https://example.org/protocols/basic/1.0/message"), "did:a", "did:b")
            fail("expected RatchetNoSessionException")
        } catch (e: RatchetNoSessionException) {
            verify(service).requestReset("did:a", "did:b", InitReason.NEW, null)
        }
    }

    @Test
    fun `nothing is sealed for a pair held since a call, and no session is asked for`() = runTest {
        whenever(service.isHeld("did:a", "did:b")).thenReturn(true)
        whenever(service.hasSession("did:a", "did:b")).thenReturn(true)

        try {
            sealer.seal(message("https://example.org/protocols/basic/1.0/message"), "did:a", "did:b")
            fail("expected RatchetNoSessionException")
        } catch (e: RatchetNoSessionException) {
            verify(service, never()).encrypt(any(), any(), any())
            verify(service, never()).requestReset(any(), any(), any(), anyOrNull())
        }
        assertTrue(sealer.awaits("did:a", "did:b"))
    }

    @Test
    fun `dl names the tag of the recipient root's list, and a recipient with no list gets none`() = runTest {
        val tag = Base64Url.encode(ByteArray(8) { 6 })
        whenever(dao.getDevice("did:b-linked")).thenReturn(DeviceEntity("did:b-linked", "did:b", ByteArray(32)))
        whenever(dao.getList("did:b")).thenReturn(DeviceListEntity("did:b", own = false, version = 3, tag = tag, blob = ByteArray(1)))
        whenever(dao.linkedDevicesOf("did:b")).thenReturn(emptyList())
        whenever(service.encrypt(any(), any(), any())).thenReturn("ciphertext".toByteArray())
        val type = "https://example.org/protocols/basic/1.0/message"

        sealer.seal(message(type), "did:a", "did:b")
        sealer.seal(message(type), "did:a", "did:b-linked")
        sealer.seal(message(type), "did:a", "did:c")

        val inner = org.mockito.kotlin.argumentCaptor<ByteArray>()
        verify(service, org.mockito.kotlin.times(3)).encrypt(eq("did:a"), any(), inner.capture())
        assertEquals(listOf(tag, tag, null), inner.allValues.map { RatchetWire.parseInner(it)!!.dl })
    }

    @Test
    fun `only the first pre-key message of a linked device carries its root's list in band`() = runTest {
        val list = ByteArray(5) { 8 }
        whenever(dao.getDevice("did:a-linked")).thenReturn(DeviceEntity("did:a-linked", "did:a", null, thisDevice = true))
        whenever(dao.getList("did:a")).thenReturn(DeviceListEntity("did:a", own = true, version = 2, tag = "t", blob = list))
        whenever(service.encrypt(any(), any(), any())).thenReturn("ciphertext".toByteArray())
        val type = "https://example.org/protocols/basic/1.0/message"

        whenever(service.isPreKey(any())).thenReturn(true)
        val first = sealer.seal(message(type), "did:a-linked", "did:b")
        val mainDevice = sealer.seal(message(type), "did:a", "did:b")
        whenever(service.isPreKey(any())).thenReturn(false)
        val later = sealer.seal(message(type), "did:a-linked", "did:b")

        assertArrayEquals(list, RatchetWire.devicesOf(first.body))
        assertNull(RatchetWire.devicesOf(mainDevice.body))
        assertNull(RatchetWire.devicesOf(later.body))
    }

    @Test
    fun `a pack for a device that parked a spare starts its session from the spare and asks for none`() = runTest {
        val ik = ByteArray(32) { 3 }
        val spare = SpareInEntity("did:a", "did:b-linked", ByteArray(32) { 4 }, ByteArray(1184) { 5 }, 1, 9L)
        whenever(dao.takeSpareIn("did:a", "did:b-linked")).thenReturn(spare)
        whenever(service.pinnedKey("did:a", "did:b-linked")).thenReturn(ik)
        whenever(service.startOutbound(any(), any(), any(), any())).thenReturn(true)
        var sessions = 0
        whenever(service.encrypt(any(), any(), any())).thenAnswer { if (sessions++ == 0) throw RatchetNoSessionException() else "ciphertext".toByteArray() }

        val sealed = sealer.seal(message("https://example.org/protocols/basic/1.0/message"), "did:a", "did:b-linked")

        assertEquals(RatchetWire.TYPE_MSG, sealed.msgType)
        val bundle = org.mockito.kotlin.argumentCaptor<PeerBundle>()
        verify(service).startOutbound(eq("did:a"), eq("did:b-linked"), bundle.capture(), eq(false))
        assertArrayEquals(ik, bundle.firstValue.ik)
        assertArrayEquals(spare.otk, bundle.firstValue.otk)
        verify(service, never()).requestReset(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `a spare with no pinned key of the device is left unspent and the pack asks for a session`() = runTest {
        whenever(service.encrypt(any(), any(), any())).thenAnswer { throw RatchetNoSessionException() }

        try {
            sealer.seal(message("https://example.org/protocols/basic/1.0/message"), "did:a", "did:b-linked")
            fail("expected RatchetNoSessionException")
        } catch (e: RatchetNoSessionException) {
            verify(dao, never()).takeSpareIn(any(), any())
            verify(service).requestReset("did:a", "did:b-linked", InitReason.NEW, null)
        }
    }

    /** This device is a linked one, [main] aside: it speaks as `did:a-linked` for the root `did:a`, and no contact has been heard from. */
    private fun TestScope.linkedSealer(requests: RootRequests, main: () -> Boolean = { false }): RatchetSealer {
        val directory = DeviceDirectory(dao)
        val introductions = Introductions({ main() }, directory::rootOf, directory::speakingDid, { _, _ -> false }, { _, _ -> "c1" }, { requests }, { false }, {}, backgroundScope)
        return RatchetSealer(dagger.Lazy { service }, directory, introductions = dagger.Lazy { introductions })
    }

    @Test
    fun `a linked device asks a contact for a session only once the contact can know it`() = runTest {
        whenever(dao.getDevice("did:a-linked")).thenReturn(DeviceEntity("did:a-linked", "did:a", null, thisDevice = true))
        whenever(service.encrypt(any(), any(), any())).thenAnswer { throw RatchetNoSessionException() }
        whenever(service.hasSession("did:a-linked", "did:b")).thenReturn(false)
        val answer = CompletableDeferred<RootRequests.Reply>()
        val requests: RootRequests = mock { onBlocking { askOnce(any(), any(), any(), any(), anyOrNull()) } doSuspendableAnswer { answer.await() } }
        val linked = linkedSealer(requests)

        try {
            linked.seal(message("https://example.org/protocols/basic/1.0/message"), "did:a-linked", "did:b")
            fail("expected RatchetNoSessionException")
        } catch (e: RatchetNoSessionException) {
            // The message waits
        }
        runCurrent()
        verify(service, never()).requestReset(any(), any(), any(), anyOrNull())

        answer.complete(RootRequests.Reply.Done(JSONObject()))
        runCurrent()
        verify(service).requestReset("did:a-linked", "did:b", InitReason.NEW, null)
    }

    @Test
    fun `a linked device with a spare sends its pre-key message with the list and asks nobody`() = runTest {
        val list = ByteArray(5) { 8 }
        whenever(dao.getDevice("did:a-linked")).thenReturn(DeviceEntity("did:a-linked", "did:a", null, thisDevice = true))
        whenever(dao.getList("did:a")).thenReturn(DeviceListEntity("did:a", own = true, version = 2, tag = "t", blob = list))
        whenever(dao.takeSpareIn("did:a-linked", "did:b")).thenReturn(SpareInEntity("did:a-linked", "did:b", ByteArray(32) { 4 }, ByteArray(1184) { 5 }, 1, 9L))
        whenever(service.pinnedKey("did:a-linked", "did:b")).thenReturn(ByteArray(32) { 3 })
        whenever(service.startOutbound(any(), any(), any(), any())).thenReturn(true)
        var sessions = 0
        whenever(service.encrypt(any(), any(), any())).thenAnswer { if (sessions++ == 0) throw RatchetNoSessionException() else "ciphertext".toByteArray() }
        whenever(service.isPreKey(any())).thenReturn(true)
        val requests: RootRequests = mock()

        val sealed = linkedSealer(requests).seal(message("https://example.org/protocols/basic/1.0/message"), "did:a-linked", "did:b")
        runCurrent()

        assertArrayEquals(list, RatchetWire.devicesOf(sealed.body))
        verifyNoInteractions(requests)
        verify(service, never()).requestReset(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `a new member is asked for a session by the main device, and not by a linked one it cannot know`() = runTest {
        whenever(service.needsSession(any(), any(), any())).thenReturn(true)
        var main = false
        val sealer = linkedSealer(mock(), { main })
        whenever(dao.thisDeviceOf("did:a")).thenReturn("did:a-linked")

        sealer.peersAdded("did:a", listOf("did:b"))
        verify(service, never()).requestReset(any(), any(), any(), anyOrNull())

        main = true
        whenever(dao.thisDeviceOf("did:a")).thenReturn(null)
        sealer.peersAdded("did:a", listOf("did:b"))
        verify(service).requestReset("did:a", "did:b", InitReason.NEW, null)
    }

    @Test
    fun `a frame that is no message of the user asks no linked device for a session, and still asks a root`() = runTest {
        whenever(dao.getDevice("did:b-linked")).thenReturn(DeviceEntity("did:b-linked", "did:b", ByteArray(32)))
        whenever(service.encrypt(any(), any(), any())).thenAnswer { throw RatchetNoSessionException() }
        val type = "https://example.org/protocols/basic/1.0/message"

        for (to in listOf("did:b-linked", "did:b")) {
            try {
                kotlinx.coroutines.withContext(NoDeviceInit()) { sealer.seal(message(type), "did:a", to) }
                fail("expected RatchetNoSessionException")
            } catch (e: RatchetNoSessionException) {
                // expected
            }
        }

        verify(service, never()).requestReset(any(), eq("did:b-linked"), any(), anyOrNull())
        verify(service).requestReset("did:a", "did:b", InitReason.NEW, null)
    }
}
