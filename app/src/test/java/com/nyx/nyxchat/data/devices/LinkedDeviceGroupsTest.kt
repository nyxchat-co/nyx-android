package com.nyx.nyxchat.data.devices

import androidx.room.Room
import androidx.room.withTransaction
import com.nyx.nyxchat.data.gcall.GroupCallKeys
import com.nyx.nyxchat.data.gcall.GroupCallSecrets
import com.nyx.nyxchat.data.gcall.RatchetPairCipher
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.database.entity.InboxState
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.ratchet.FakeRatchetCrypto
import com.nyx.nyxchat.data.ratchet.RatchetCrypto
import com.nyx.nyxchat.data.ratchet.RatchetCryptoProvider
import com.nyx.nyxchat.data.ratchet.RatchetFrame
import com.nyx.nyxchat.data.ratchet.RatchetInitSender
import com.nyx.nyxchat.data.ratchet.RatchetPeerDirectory
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.data.ratchet.RatchetWire
import com.nyx.nyxchat.data.ratchet.ReceiveOutcome
import com.nyx.nyxchat.domain.gcall.GroupCallFrameKeys
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * What a linked device cannot do in a group, because the group's DID is its root's and the root's sessions are on the main device:
 * an invite it made itself would be answered where nothing can open the answer, so the main device sends it, and in a group call it would
 * hear nobody and be heard by nobody, so it is in none.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkedDeviceGroupsTest {

    private companion object {
        const val ROOT = "did:peer:2.EzRoot"
        const val LINKED = "did:peer:2.EzLinked"
        const val MEMBER = "did:peer:2.EzMember"
        const val NOW = 1_800_000_000_000L
    }

    private val open = mutableListOf<TestAppDatabase>()

    @After
    fun tearDown() = open.forEach { it.close() }

    private inner class Device(name: String, private val known: Set<Pair<String, String>> = emptySet()) {
        val initSender: RatchetInitSender = mock()
        val service: RatchetService

        init {
            val direct = Executor { it.run() }
            val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(direct)
                .setTransactionExecutor(direct)
                .build()
            open += database
            val crypto = FakeRatchetCrypto(name)
            val provider = object : RatchetCryptoProvider {
                override fun get(): RatchetCrypto = crypto

                override fun release() = Unit
            }
            val directory = object : RatchetPeerDirectory by mock() {
                override suspend fun isKnownPeer(ourDid: String, peerDid: String) = (ourDid to peerDid) in known
            }
            val transaction = object : DatabaseTransactionRunner {
                override suspend fun <R> invoke(block: suspend () -> R): R = database.withTransaction { block() }
            }
            service = RatchetService(database.ratchetDao(), database.inboxJournalDao(), transaction, provider, directory, dagger.Lazy { initSender }, { NOW })
        }

        suspend fun startFrom(other: Device, ourDid: String, otherDid: String) = assertTrue(service.startOutbound(ourDid, otherDid, other.service.mintBundle(otherDid)))

        suspend fun receive(ct: ByteArray): ReceiveOutcome = service.receive(
            RatchetFrame(ROOT, MEMBER, listOf(ROOT), ct, "digest", NOW / 1000),
            InboxJournalEntity("digest", MEMBER, "outer", null, InboxState.PENDING.name, 0, NOW),
        ) { it.body }
    }

    @Test
    fun `the accept of an invite the main device sent for a linked one opens there`() = runTest {
        val main = Device("main")
        val invitee = Device("invitee")
        invitee.startFrom(main, MEMBER, ROOT)

        val accept = invitee.service.encrypt(MEMBER, ROOT, RatchetWire.innerBytes("accept", "group-invite-accept", "{}", NOW))

        assertTrue(main.receive(accept) is ReceiveOutcome.Admitted)
    }

    @Test
    fun `the accept of an invite a linked device sent itself, as the first release does, is lost on the main device, which asks for nothing`() = runTest {
        // Given the invite names the root and carries a bundle from the linked device's own account
        val linked = Device("linked")
        val main = Device("main")
        main.service.mintBundle(ROOT)
        val invitee = Device("invitee")
        invitee.startFrom(linked, MEMBER, ROOT)

        // When the invitee answers the root
        val accept = invitee.service.encrypt(MEMBER, ROOT, RatchetWire.innerBytes("accept", "group-invite-accept", "{}", NOW))

        // Then the main device, whose queue the root is, drops it; only the device that sent the invite could open it
        assertTrue(main.receive(accept) is ReceiveOutcome.Dropped)
        verifyNoInteractions(main.initSender)
        assertTrue(linked.receive(accept) is ReceiveOutcome.Admitted)
    }

    private val secret = GroupCallSecrets.newSecret()

    private fun keysOf(device: Device, speaksAs: String, pid: String, peer: String) = GroupCallKeys(
        secret,
        speaksAs,
        "call",
        pid,
        { mapOf(peer to peer) },
        RatchetPairCipher(device.service, dagger.Lazy { mock() }),
        object : GroupCallFrameKeys by mock() {
            override fun setKey(pid: String, material: ByteArray, index: Int) = Unit
        },
    )

    @Test
    fun `a linked device in a group call can neither give its key to a member nor take one, even when it seals as itself`() = runTest {
        // Given a member with a session to each device of the account, as the group's messages leave it
        val main = Device("main")
        val linked = Device("linked")
        val member = Device("member")
        member.startFrom(main, MEMBER, ROOT)
        main.startFrom(member, ROOT, MEMBER)
        member.startFrom(linked, MEMBER, LINKED)
        linked.startFrom(member, LINKED, MEMBER)
        val ourPid = GroupCallSecrets.newPid(secret, ROOT)
        val memberPid = GroupCallSecrets.newPid(secret, MEMBER)
        val atMember = keysOf(member, MEMBER, memberPid, ROOT)

        // The main device is the control
        val fromMain = keysOf(main, ROOT, ourPid, MEMBER).sealed(memberPid)
        assertEquals(GroupCallKeys.Result.Proven(ourPid, ROOT), atMember.receive(ourPid, fromMain!!))

        // As the app runs today the linked device speaks as the root, and has no session of it
        val asRoot = keysOf(linked, ROOT, ourPid, MEMBER)
        assertNull(asRoot.sealed(memberPid))
        assertEquals(GroupCallKeys.Result.Dropped, asRoot.receive(memberPid, atMember.sealed(ourPid)!!))

        // Speaking as itself does not help: the member looks only in the root's session, and answers in it
        val asItself = keysOf(linked, LINKED, ourPid, MEMBER)
        val fromLinked = asItself.sealed(memberPid)
        assertNotNull(fromLinked)
        assertEquals(GroupCallKeys.Result.Dropped, atMember.receive(ourPid, fromLinked!!))
        assertEquals(GroupCallKeys.Result.Dropped, asItself.receive(memberPid, atMember.sealed(ourPid)!!))
    }
}
