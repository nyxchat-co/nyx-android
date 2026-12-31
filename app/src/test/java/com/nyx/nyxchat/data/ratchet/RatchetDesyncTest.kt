package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.entity.ContactEntity
import com.nyx.nyxchat.data.local.database.entity.ContactPictureEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.receipts.DeliveredReceiptBatcher
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.model.PeerBundle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The desync cases of the pairwise ratchet over two app instances and a fake mediator
 * ([RatchetNetwork]): after each, both sides converge, and a message is stored at most once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RatchetDesyncTest {

    private companion object {
        /** Past the fake engine's gap of 1000 sends, yet taken in order; more frames only made the test slow enough to hit the runTest timeout under load. */
        const val LONG_QUEUE = 1_100

        /** More than the fake engine's gap of 1000 sends, of which the first [GAP_EXPIRED] are gone when the receiver is back. */
        const val GAP_QUEUE = 1_150
        const val GAP_EXPIRED = 1_100
        const val RESEND_CAP = 500
        const val CAROL = "did:peer:2.EzCarol"
        const val MOVED = "did:peer:2.EzMoved"
        const val MOVED_AGAIN = "did:peer:2.EzMovedAgain"
        const val ALICE_LAPTOP = "did:peer:2.EzAliceLaptop"
        const val BOB_ELSEWHERE = "did:peer:2.EzBobElsewhere"
        const val MINUTE_MS = 60_000L
        const val HOUR_MS = 60 * MINUTE_MS
        const val DAY_MS = 24 * HOUR_MS
        const val WEEK_MS = 7 * DAY_MS
    }

    private val networks = RatchetNetworks()

    @After
    fun tearDown() = networks.close()

    private fun TestScope.network() = networks.open(this)

    @Test
    fun `two devices talk through the ratchet and store each message once`() = runTest {
        val net = network()
        val chat = net.chatting()

        chat.alice.send(chat.chatA, ALICE, "one")
        net.settle()
        chat.bob.send(chat.chatB, BOB, "two")
        net.settle()
        chat.alice.send(chat.chatA, ALICE, "three")
        net.settle()

        assertEquals(listOf("hi", "one", "three"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(listOf("two"), chat.alice.textsFrom(chat.chatA, BOB))
        // Bob's receipts travel behind his next frame to Alice: "one" went with "two", "three" waits for his next
        chat.bob.releaseReceipts(chat.chatB, ALICE)
        assertTrue(chat.alice.allMessages().filter { it.senderId == ALICE }.all { it.status == "DELIVERED" })
    }

    // an old backup restored

    /**
     * Alice and Bob talk, Alice backs up, they talk some more, and Alice's phone is lost and restored
     * from the old archive onto [Restored.alice]. What the archive lacks: Alice's "three" and Bob's "four".
     */
    private suspend fun restoredAlice(net: RatchetNetwork, chat: Chat, bobOnline: Boolean): Restored {
        chat.bob.send(chat.chatB, BOB, "two")
        net.settle()
        val archive = net.backupOf(chat.alice)
        net.tick()
        chat.alice.send(chat.chatA, ALICE, "three")
        net.settle()
        val four = chat.bob.send(chat.chatB, BOB, "four")
        net.settle()
        chat.alice.online = false
        chat.alice.disconnect()
        chat.bob.online = bobOnline
        val restored = net.restoredFrom(archive, "alice2", ALICE)
        return Restored(restored, four.id, archive)
    }

    private class Restored(val alice: RatchetPeer, val fourId: String, val archive: ByteArray)

    private fun RatchetPeer.timeOf(conversationId: String, text: String) = messagesOf(conversationId).first { it.content == text }.timestamp

    private fun haveUntilOf(init: WireFrame): Long? = JSONObject(init.body).let { if (it.has("have_until")) it.getLong("have_until") else null }

    @Test
    fun `a restored device with its peer online gets the peer's newer messages back once, at the time they were written, and both keep talking`() = runTest {
        val net = network()
        val chat = net.chatting()
        val restored = restoredAlice(net, chat, bobOnline = true)
        val alice2 = restored.alice

        alice2.connect()
        net.settle()

        // What the archive had stays, and what Bob sent after it comes back, once
        assertEquals(net.trace(), listOf("two", "four"), alice2.textsFrom(chat.chatA, BOB))
        alice2.releaseReceipts(chat.chatA, BOB)
        assertEquals("Bob's copy is still delivered after the resend", "DELIVERED", chat.bob.statusOf(BOB, restored.fourId))
        // Bob took the restore silently: nothing was added to his chat
        assertEquals(listOf("hi", "three"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(1, chat.bob.sessionCount(BOB, ALICE))
        assertEquals(1, alice2.sessionCount(ALICE, BOB))
        // The recovered message sits where Bob wrote it, not at the time of the resend
        assertEquals(chat.bob.timeOf(chat.chatB, "four"), alice2.timeOf(chat.chatA, "four"))

        // Both directions work on the new sessions, and each message is stored once
        net.tick()
        alice2.send(chat.chatA, ALICE, "five")
        net.settle()
        chat.bob.send(chat.chatB, BOB, "six")
        net.settle()
        assertEquals(listOf("hi", "three", "five"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(listOf("two", "four", "six"), alice2.textsFrom(chat.chatA, BOB))
        assertEquals(listOf("hi", "two", "four", "five", "six"), alice2.messagesOf(chat.chatA).map { it.content })
        assertTrue(alice2.allMessages().filter { it.senderId == ALICE }.all { it.status == "DELIVERED" })
        assertEquals(0, chat.bob.journalRows("PENDING"))
        assertEquals(0, alice2.journalRows("PENDING"))
    }

    /** [phone] of Alice moves her chat with Bob to [to] and tells him; what Bob does with it is up to [settle]. */
    private suspend fun aliceMoves(net: RatchetNetwork, phone: RatchetPeer, to: String = MOVED) {
        net.tick()
        phone.sendMove(ALICE, BOB, to)
        net.tick()
    }

    private suspend fun RatchetPeer.contactOf(conversationId: String) = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(conversationId)!!).participants.single { !it.isCurrentUser }

    @Test
    fun `a device restored from before its chat moved to another DID is taken back on the old one and owed no history, in a hidden chat too`() = runTest {
        for (hidden in listOf(false, true)) {
            val net = network()
            val chat = net.chatting()
            val bobDb = chat.bob.database
            bobDb.contactPictureDao().put(ContactPictureEntity(chat.chatB, byteArrayOf(-1, -40, -1, 7), rev = 1))
            val archive = net.backupOf(chat.alice)
            chat.bob.handleMoves()
            aliceMoves(net, chat.alice)
            net.settle()
            bobDb.openHelper.writableDatabase.execSQL("UPDATE conversations SET is_hidden = ${if (hidden) 1 else 0}")
            bobDb.groupInviteDao().insertIncomingInvite(IncomingGroupInviteEntity("i-1", "g-1", "did:group:alice", MOVED, "Alice", nonce = "n-1", receivedAt = 1, status = "ACCEPTED"))
            bobDb.contactDao().insertContact(ContactEntity(id = chat.chatB, displayName = "Alice", did = MOVED))
            val missed = chat.bob.send(chat.chatB, BOB, "missed")
            // A mark, and a copy still waiting for a session with the DID left behind
            bobDb.openHelper.writableDatabase.execSQL("UPDATE conversations SET verified_via = 'SCAN', verified_at = 1 WHERE id = '${chat.chatB}'")
            bobDb.messageDao().insertRecipients(listOf(MessageRecipientEntity(missed.id, MOVED, MessageRecipientStatus.AWAITING_SESSION.name, updatedAt = 1)))
            chat.alice.online = false
            chat.alice.disconnect()

            val alice2 = net.restoredFrom(archive, "alice2", ALICE)
            val sentBefore = net.mediator.posted.size
            alice2.connect()
            alice2.send(chat.chatA, ALICE, "after the restore")
            net.settle()

            assertEquals(net.trace(), listOf("hi", "after the restore"), chat.bob.textsFrom(chat.chatB, ALICE))
            assertEquals(emptyList<String>(), alice2.textsFrom(chat.chatA, BOB))
            assertEquals("nothing goes to the DID left behind", emptyList<String>(), net.mediator.posted.drop(sentBefore).filter { it.to == MOVED }.map { it.type })
            assertEquals(chat.bob.participant(ALICE, false), chat.bob.contactOf(chat.chatB))
            assertEquals("the move and the way back keep the user's picture for the contact", 1L, bobDb.contactPictureDao().revOf(chat.chatB))
            assertEquals(ALICE, bobDb.contactDao().getContactById(chat.chatB)?.did)
            assertEquals("the group member stays tied to the contact", ALICE, bobDb.groupInviteDao().getIncomingInviteById("i-1")?.inviterPairwiseDid)
            assertEquals(0, chat.bob.sessionCount(BOB, MOVED))
            assertNull(bobDb.conversationDao().getConversationById(chat.chatB)!!.verifiedVia)
            assertEquals(1, chat.bob.messagesOf(chat.chatB).count { it.content == SystemLineCodec.restoredContent() })
            // Once for the move and once for the way back
            verify(chat.bob.advertiser, times(2)).advertiseLater(BOB)
            assertEquals("the backup is marked out of date with the move, not after it", listOf(true), chat.bob.backupMarkedInTransaction)

            // The DID it had meanwhile is a stranger's now, and the chat can move again
            net.clock.advance(HOUR_MS)
            assertEquals(InitOutcome.REFUSED_UNKNOWN_PEER, chat.bob.service.acceptInit(BOB, MOVED, net.clock.seconds, restoredInit(chat.alice, MOVED)))
            aliceMoves(net, alice2, to = MOVED_AGAIN)
            net.settle()
            assertEquals(1, chat.bob.sessionCount(BOB, MOVED_AGAIN))
            assertEquals(ALICE, chat.bob.contactOf(chat.chatB).formerDid)
        }
    }

    private suspend fun restoredInit(from: RatchetPeer, did: String, reason: String = "restored") = from.service.mintBundle(did).encoded().put("reason", reason)

    /** Bob's chat with Alice after she moved it and then restored the archive taken before; [meanwhile] runs on Bob between the two. */
    private suspend fun TestScope.movedAndRestored(meanwhile: suspend (RatchetPeer) -> Unit = {}): RatchetPeer {
        val net = network()
        val chat = net.chatting()
        val archive = net.backupOf(chat.alice)
        chat.bob.handleMoves()
        aliceMoves(net, chat.alice)
        net.settle()
        meanwhile(chat.bob)
        chat.alice.online = false
        chat.alice.disconnect()
        net.restoredFrom(archive, "alice2", ALICE).connect()
        net.settle()
        assertEquals(net.trace(), ALICE, chat.bob.contactOf(chat.chatB).userId)
        return chat.bob
    }

    @Test
    fun `the contact's linked devices follow the chat back`() = runTest {
        val bob = movedAndRestored {
            it.database.deviceDao().putDevice(DeviceEntity(ALICE_LAPTOP, MOVED, ik = null))
            it.database.deviceDao().putList(DeviceListEntity(MOVED, own = false, version = 1, tag = "tag", blob = byteArrayOf(2)))
        }

        assertEquals(ALICE, bob.database.deviceDao().getDevice(ALICE_LAPTOP)?.rootDid)
        assertNull(bob.database.deviceDao().getList(MOVED))
    }

    @Test
    fun `the payment mark of the DID the contact leaves on the way back is forgotten once the move is committed`() = runTest {
        assertEquals(listOf(listOf(MOVED) to false), movedAndRestored().marksForgotten)
    }

    @Test
    fun `a session left under the former DID does not keep the chat from going back, and what it owed is dropped`() = runTest {
        val net = network()
        val chat = net.chatting()
        chat.bob.handleMoves()
        aliceMoves(net, chat.alice)
        net.settle()
        // A send that held the former DID across the move starts the pair again
        chat.bob.service.startOutbound(BOB, ALICE, chat.alice.service.mintBundle(ALICE))
        chat.bob.service.oweResend(BOB, ALICE)

        net.clock.advance(MINUTE_MS)
        assertEquals(InitOutcome.ACCEPTED_FORMER_DID, chat.bob.service.acceptInit(BOB, ALICE, net.clock.seconds, restoredInit(chat.alice, ALICE)))

        assertEquals(ALICE, chat.bob.contactOf(chat.chatB).userId)
        assertEquals(1, chat.bob.sessionCount(BOB, ALICE))
        assertEquals(false, chat.bob.service.owedOf(BOB, ALICE)?.resend)
    }

    @Test
    fun `a former DID that another chat or a group member holds takes nothing back`() = runTest {
        val holders = listOf<suspend (RatchetPeer) -> Unit>(
            { it.seedDirect(BOB_ELSEWHERE, ALICE) },
            { it.database.groupMemberDao().insertMember(GroupMemberEntity(groupId = "g-2", groupDid = ALICE, displayName = "Member", addedAt = 1)) },
        )
        for (holder in holders) {
            val net = network()
            val chat = net.chatting()
            chat.bob.handleMoves()
            aliceMoves(net, chat.alice)
            net.settle()
            holder(chat.bob)

            assertEquals(InitOutcome.REFUSED_UNKNOWN_PEER, chat.bob.service.acceptInit(BOB, ALICE, net.clock.seconds, restoredInit(chat.alice, ALICE)))
            assertEquals(MOVED, chat.bob.contactOf(chat.chatB).userId)
            assertEquals(1, chat.bob.sessionCount(BOB, MOVED))
        }
    }

    @Test
    fun `an init from the DID a contact moved away from changes nothing unless a restore of that chat sent it after the move`() = runTest {
        val net = network()
        val chat = net.chatting()
        val otherChat = chat.bob.seedDirect(BOB_ELSEWHERE, CAROL)
        chat.bob.handleMoves()
        val beforeTheMove = net.clock.seconds
        aliceMoves(net, chat.alice)
        net.settle()
        val moved = chat.bob.contactOf(chat.chatB)
        suspend fun init(reason: String = "restored", to: String = BOB, from: String = ALICE, at: Long = net.clock.seconds, spoil: JSONObject.() -> Unit = {}) = chat.bob.service.acceptInit(to, from, at, restoredInit(chat.alice, from, reason).apply(spoil))

        for (reason in listOf("failed", "new", "rekey")) assertEquals(reason, InitOutcome.REFUSED_UNKNOWN_PEER, init(reason))
        assertEquals("sent before the move", InitOutcome.REFUSED_STALE, init(at = beforeTheMove))
        assertEquals("to our DID in another chat", InitOutcome.REFUSED_UNKNOWN_PEER, init(to = BOB_ELSEWHERE))
        assertEquals("from the former DID of nobody", InitOutcome.REFUSED_UNKNOWN_PEER, init(from = MALLORY))
        assertEquals(InitOutcome.REFUSED_MALFORMED, init { remove(PeerBundle.FIELD_KEM) })
        chat.bob.crypto.failStartOutbound = RatchetCryptoException(RatchetFailure.NON_CONTRIBUTORY_KEY)
        assertEquals("a bundle the engine refuses", InitOutcome.REFUSED_MALFORMED, init())
        chat.bob.crypto.failStartOutbound = null

        assertEquals(moved, chat.bob.contactOf(chat.chatB))
        assertEquals(1, chat.bob.sessionCount(BOB, MOVED))
        assertEquals(0, chat.bob.sessionCount(BOB, ALICE))
        assertEquals(CAROL, chat.bob.contactOf(otherChat).userId)

        // At most one init in ten minutes, counted over both DIDs of the contact
        assertEquals(InitOutcome.ACCEPTED, init(from = MOVED))
        assertEquals(InitOutcome.REFUSED_RATE_LIMITED, init())
        assertEquals(1, chat.bob.sessionCount(BOB, MOVED))

        chat.bob.database.conversationDao().deleteConversationById(chat.chatB)
        net.clock.advance(HOUR_MS)
        assertEquals("the chat was deleted", InitOutcome.REFUSED_UNKNOWN_PEER, init())
    }

    @Test
    fun `a move and a restore made while the peer was offline are both applied, the restore last`() = runTest {
        val net = network()
        net.clock.advance(-HOUR_MS)
        val chat = net.chatting()
        val archive = net.backupOf(chat.alice)
        chat.bob.handleMoves()
        chat.bob.online = false
        aliceMoves(net, chat.alice)
        chat.alice.online = false
        chat.alice.disconnect()
        net.restoredFrom(archive, "alice2", ALICE).connect()

        net.clock.advance(HOUR_MS)
        chat.bob.online = true
        net.settle()

        assertEquals(net.trace(), chat.bob.participant(ALICE, false), chat.bob.contactOf(chat.chatB))
    }

    @Test
    fun `an init taken before the move and played again after it changes nothing, though its clock ran ahead and the journal has forgotten it`() = runTest {
        val net = network()
        val chat = net.chatting()
        val archive = net.backupOf(chat.alice)
        chat.bob.handleMoves()
        chat.alice.online = false
        chat.alice.disconnect()
        val alice2 = net.restoredFrom(archive, "alice2", ALICE)
        val body = restoredInit(alice2, ALICE).toString()
        val ahead = net.clock.seconds + 5 * DAY_MS / 1_000
        fun init(copy: String) = WireFrame("init-1", ALICE, BOB, RatchetWire.TYPE_INIT, body, ahead, net.clock.nowMs, payloadKey = copy)
        net.inject(init("first copy"))
        net.settle()
        assertEquals(ahead, chat.bob.database.ratchetDao().getPeer(BOB, ALICE)?.lastInitTime)

        aliceMoves(net, alice2)
        net.settle()
        val moved = chat.bob.contactOf(chat.chatB)
        assertEquals(MOVED, moved.userId)
        net.clock.advance(32 * DAY_MS)
        chat.bob.database.inboxJournalDao().pruneSettledBefore(net.clock.nowMs - AppConstants.WebSocket.INBOX_JOURNAL_RETENTION_MS)
        net.inject(init("second copy"))
        net.settle()

        assertEquals(net.trace(), moved, chat.bob.contactOf(chat.chatB))
        assertEquals(1, chat.bob.sessionCount(BOB, MOVED))
    }

    @Test
    fun `a blocked contact that comes back on its former DID stays blocked`() = runTest {
        val net = network()
        val chat = net.chatting()
        val archive = net.backupOf(chat.alice)
        chat.bob.handleMoves()
        aliceMoves(net, chat.alice)
        net.settle()
        chat.bob.database.conversationDao().setBlocked(chat.chatB, true)
        chat.alice.online = false
        chat.alice.disconnect()

        val alice2 = net.restoredFrom(archive, "alice2", ALICE)
        alice2.connect()
        net.settle()
        alice2.send(chat.chatA, ALICE, "after the restore")
        net.settle()

        assertEquals(ALICE, chat.bob.contactOf(chat.chatB).userId)
        assertTrue(chat.bob.database.conversationDao().getConversationById(chat.chatB)!!.blocked)
        assertEquals(net.trace(), listOf("hi"), chat.bob.textsFrom(chat.chatB, ALICE))
    }

    @Test
    fun `a restored device whose peer is away for a week keeps its new message waiting, and the week-old init brings both back`() = runTest {
        val net = network()
        val chat = net.chatting()
        val restored = restoredAlice(net, chat, bobOnline = false)
        val alice2 = restored.alice
        val before = net.mediator.posted.size
        alice2.connect()
        net.settle()

        // A message written now has no session to go on: it is sent as any message is, dimmed, and nothing but the init leaves
        net.tick()
        val five = alice2.send(chat.chatA, ALICE, "five")
        net.settle()
        assertEquals("SENDING", alice2.statusOf(ALICE, five.id))
        assertEquals(listOf(RatchetWire.TYPE_INIT), net.mediator.posted.drop(before).filter { it.from == ALICE }.map { it.type })

        // The sweep leaves it waiting, however long that takes
        net.clock.advance(WEEK_MS + MINUTE_MS)
        alice2.sweepStale()
        assertEquals("SENDING", alice2.statusOf(ALICE, five.id))

        // Bob comes back: the init is a week old, well inside its 30 days
        chat.bob.online = true
        net.settle()

        // The waiting message goes out with the session, and Bob's "four" is back at the time he wrote it, before "five"
        assertEquals(net.trace(), listOf("hi", "three", "five"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(listOf("two", "four"), alice2.textsFrom(chat.chatA, BOB))
        chat.bob.releaseReceipts(chat.chatB, ALICE)
        assertEquals("DELIVERED", alice2.statusOf(ALICE, five.id))
        assertEquals(listOf("hi", "two", "four", "five"), alice2.messagesOf(chat.chatA).map { it.content })
        assertEquals(chat.bob.timeOf(chat.chatB, "four"), alice2.timeOf(chat.chatA, "four"))
        chat.bob.send(chat.chatB, BOB, "six")
        net.settle()
        assertEquals(listOf("two", "four", "six"), alice2.textsFrom(chat.chatA, BOB))
        assertEquals(0, chat.bob.journalRows("PENDING"))
        assertEquals(0, alice2.journalRows("PENDING"))
    }

    @Test
    fun `an init that waited past 30 days is refused, and the next connect's fresh one brings back what the 30 days still reach, which is not Bob's four`() = runTest {
        val net = network()
        val chat = net.chatting()
        val restored = restoredAlice(net, chat, bobOnline = false)
        val alice2 = restored.alice
        alice2.connect()
        net.settle()
        net.tick()
        val five = alice2.send(chat.chatA, ALICE, "five")

        net.clock.advance(31 * DAY_MS)
        alice2.sweepStale()
        assertEquals("SENDING", alice2.statusOf(ALICE, five.id))
        chat.bob.online = true
        net.settle()
        // The old init is refused; Bob owes nothing and has no session with the new device
        assertEquals(1, chat.bob.sessionCount(BOB, ALICE))
        assertEquals(listOf("hi", "three"), chat.bob.textsFrom(chat.chatB, ALICE))

        // The next connect of the restored device finds it still has no session and asks again
        alice2.connect()
        net.settle()
        assertEquals(net.trace(), listOf("hi", "three", "five"), chat.bob.textsFrom(chat.chatB, ALICE))
        chat.bob.releaseReceipts(chat.chatB, ALICE)
        assertEquals("DELIVERED", alice2.statusOf(ALICE, five.id))
        // Bob wrote "four" 31 days ago, past what a resend reaches: it is not recovered, though the lost phone took it
        assertEquals(listOf("two"), alice2.textsFrom(chat.chatA, BOB))
        // The lost phone's receipt for "four" is gone with it, so Bob's copy stays SENT
        assertEquals("SENT", chat.bob.statusOf(BOB, restored.fourId))
    }

    @Test
    fun `a restored device names the newest message of its archive in every init, whatever it stores meanwhile, so a peer that was away still resends everything after it`() = runTest {
        val net = network()
        val chat = net.chatting()
        // Carol is online throughout; Alice talks with her too
        val carol = net.peer("carol", CAROL)
        val chatAC = chat.alice.seedDirect(ALICE, CAROL)
        val chatCA = carol.seedDirect(CAROL, ALICE)
        carol.connect()
        val restored = restoredAlice(net, chat, bobOnline = false)
        val alice2 = restored.alice
        val archived = alice2.allMessages().maxOf { it.timestamp }

        // The first init to Bob is not taken (he is away); Alice goes on with Carol, which stores messages newer than the archive
        alice2.connect()
        net.settle()
        net.tick(60)
        carol.send(chatCA, CAROL, "from Carol")
        net.settle()
        alice2.send(chatAC, ALICE, "to Carol")
        net.settle()
        assertTrue(alice2.allMessages().maxOf { it.timestamp } > archived)
        // Ten minutes on, the connect finds Bob still without a session and asks him again
        net.clock.advance(11 * MINUTE_MS)
        alice2.connect()
        net.settle()
        val inits = net.mediator.postedTo(BOB, RatchetWire.TYPE_INIT).filter { it.from == ALICE }
        assertEquals(net.trace(), listOf(archived, archived), inits.map(::haveUntilOf))

        // Bob is back: what he sent after the archive, which is all older than what Alice stored with Carol, comes back
        chat.bob.online = true
        net.settle()

        assertEquals(net.trace(), listOf("two", "four"), alice2.textsFrom(chat.chatA, BOB))
        assertEquals(listOf("from Carol"), alice2.textsFrom(chatAC, CAROL))
        assertEquals(0, alice2.journalRows("PENDING"))
    }

    @Test
    fun `a restored device whose archive held no message tells its peers zero, so what was delivered during the week comes back`() = runTest {
        val net = network()
        val chat = net.chatting()
        // An archive written before the first message: its owner then chats for a week, and the phone is lost
        chat.alice.database.openHelper.writableDatabase.execSQL("DELETE FROM messages")
        val archive = net.backupOf(chat.alice)
        net.tick()
        chat.bob.send(chat.chatB, BOB, "one")
        net.settle()
        chat.bob.send(chat.chatB, BOB, "two")
        net.settle()
        chat.alice.releaseReceipts(chat.chatA, BOB)
        assertEquals("DELIVERED", chat.bob.allMessages().first { it.content == "one" }.status)
        chat.alice.online = false
        chat.alice.disconnect()
        val alice2 = net.restoredFrom(archive, "alice2", ALICE)

        alice2.connect()
        net.settle()

        // Bob delivered both to the lost phone: only the zero makes him send them again
        assertEquals(listOf(0L), net.mediator.postedTo(BOB, RatchetWire.TYPE_INIT).filter { it.from == ALICE }.map(::haveUntilOf))
        assertEquals(net.trace(), listOf("one", "two"), alice2.textsFrom(chat.chatA, BOB))
    }

    @Test
    fun `a message composed before the restore point and posted after it is resent, as the bound is when it left the device`() = runTest {
        val net = network()
        val chat = net.chatting()
        chat.bob.send(chat.chatB, BOB, "two")
        net.settle()
        val archive = net.backupOf(chat.alice)
        val archived = chat.alice.allMessages().maxOf { it.timestamp }
        // Alice's phone is lost. Bob, who typed "late" before "two" and had no network, posts it now: it is sealed for a session that is gone
        chat.alice.online = false
        chat.alice.disconnect()
        net.tick()
        val late = chat.bob.send(chat.chatB, BOB, "late", at = archived - 1_000L)
        net.settle()
        val alice2 = net.restoredFrom(archive, "alice2", ALICE)

        alice2.connect()
        net.settle()

        // "late" was composed before have_until but left Bob's device after it, so it is not in the backup and is owed
        assertEquals(listOf(archived), net.mediator.postedTo(BOB, RatchetWire.TYPE_INIT).filter { it.from == ALICE }.map(::haveUntilOf).distinct())
        assertEquals(net.trace(), listOf("late", "two"), alice2.textsFrom(chat.chatA, BOB))
        assertEquals("SENT", chat.bob.statusOf(BOB, late.id))
    }

    // both sides restore

    @Test
    fun `both devices restored from old archives converge, and a message that only one archive holds arrives once`() = runTest {
        val net = network()
        val chat = net.chatting()
        chat.bob.send(chat.chatB, BOB, "two")
        net.settle()
        val bobArchive = net.backupOf(chat.bob)
        // Bob is offline when Alice writes "late": the mediator has it, he does not, and her archive holds it as sent
        chat.bob.online = false
        val late = chat.alice.send(chat.chatA, ALICE, "late")
        net.settle()
        val aliceArchive = net.backupOf(chat.alice)
        chat.alice.online = false
        chat.alice.disconnect()
        chat.bob.disconnect()

        val alice2 = net.restoredFrom(aliceArchive, "alice2", ALICE)
        val bob2 = net.restoredFrom(bobArchive, "bob2", BOB)
        alice2.connect()
        bob2.connect()
        net.settle()

        // The frame the mediator held was sealed for a session that is gone: nothing shows of it, and the resend replaces it
        assertEquals(net.trace(), listOf("hi", "late"), bob2.textsFrom(chat.chatB, ALICE))
        assertEquals(listOf("two"), alice2.textsFrom(chat.chatA, BOB))
        bob2.releaseReceipts(chat.chatB, ALICE)
        assertEquals("DELIVERED", alice2.statusOf(ALICE, late.id))
        alice2.send(chat.chatA, ALICE, "five")
        net.settle()
        bob2.send(chat.chatB, BOB, "six")
        net.settle()
        assertEquals(listOf("hi", "late", "five"), bob2.textsFrom(chat.chatB, ALICE))
        assertEquals(listOf("two", "six"), alice2.textsFrom(chat.chatA, BOB))
        assertEquals(0, bob2.journalRows("PENDING"))
        assertEquals(0, alice2.journalRows("PENDING"))
        assertTrue(alice2.sessionCount(ALICE, BOB) in 1..4)
        assertTrue(bob2.sessionCount(BOB, ALICE) in 1..4)
    }

    // simultaneous inits

    @Test
    fun `two inits sent at the same moment end with both sides on a working session and every message once`() = runTest {
        val net = network()
        val chat = net.chatting()
        chat.alice.service.requestReset(ALICE, BOB, InitReason.FAILED)
        chat.bob.service.requestReset(BOB, ALICE, InitReason.FAILED)
        // Written while the inits are on the wire, so they are sealed for the sessions the inits replace
        val x = chat.alice.send(chat.chatA, ALICE, "x")
        val y = chat.bob.send(chat.chatB, BOB, "y")
        net.settle()

        assertEquals(net.trace(), listOf("hi", "x"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(listOf("y"), chat.alice.textsFrom(chat.chatA, BOB))
        // Both sides took the other's message, once. Each receipt waits behind the next frame to its sender, which is the
        // resend of the message sealed for the replaced session, in the new one, so both receipts arrive
        assertEquals(net.trace(), "DELIVERED", chat.alice.statusOf(ALICE, x.id))
        assertEquals("DELIVERED", chat.bob.statusOf(BOB, y.id))
        chat.alice.send(chat.chatA, ALICE, "z")
        net.settle()
        chat.bob.send(chat.chatB, BOB, "w")
        net.settle()
        assertEquals(listOf("hi", "x", "z"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(listOf("y", "w"), chat.alice.textsFrom(chat.chatA, BOB))
        assertTrue(chat.alice.sessionCount(ALICE, BOB) in 1..4)
        assertTrue(chat.bob.sessionCount(BOB, ALICE) in 1..4)
        assertEquals(0, chat.bob.journalRows("PENDING"))
        assertEquals(0, chat.alice.journalRows("PENDING"))
    }

    // long offline

    @Test
    fun `a device offline with 1100 frames queued takes them all in order, once, and every receipt comes back`() = runTest {
        val net = network()
        val chat = net.chatting()
        chat.bob.online = false
        chat.bob.disconnect()

        val sent = (1..LONG_QUEUE).map { chat.alice.send(chat.chatA, ALICE, "m$it") }
        net.settle()
        assertEquals(LONG_QUEUE, net.mediator.waiting(setOf(BOB)))

        chat.bob.online = true
        chat.bob.connect()
        net.settle()

        assertEquals(listOf("hi") + (1..LONG_QUEUE).map { "m$it" }, chat.bob.textsFrom(chat.chatB, ALICE))
        // The receipts wait for Bob's next frame; the queue holds MAX_IDS_PER_PAIR ids to a peer, and sends them 64 to a frame
        chat.bob.releaseReceipts(chat.chatB, ALICE)
        assertEquals(DeliveredReceiptBatcher.MAX_IDS_PER_PAIR, sent.count { chat.alice.statusOf(ALICE, it.id) == "DELIVERED" })
        assertEquals(0, chat.bob.journalRows("PENDING"))
        assertEquals(0, chat.alice.journalRows("PENDING"))
        // Nothing was asked for again: the queue was in order, so no session needed replacing
        assertEquals(emptyList<String>(), net.mediator.posted.filter { it.type == RatchetWire.TYPE_INIT }.map { it.from })
    }

    @Test
    fun `frames that expired at the mediator leave a gap the engine refuses, and the reset resends the oldest 500`() = runTest {
        val net = network()
        val chat = net.chatting()
        chat.bob.online = false
        chat.bob.disconnect()
        net.tick(3_600)

        val sent = (1..GAP_QUEUE).map { chat.alice.send(chat.chatA, ALICE, "m$it") }
        net.settle()
        // The mediator keeps a frame 30 days; the oldest of these are gone by the time Bob is back
        assertEquals(GAP_EXPIRED, net.mediator.expireOldest(BOB, GAP_EXPIRED))

        chat.bob.online = true
        chat.bob.connect()
        net.settle()

        // The frames that survived are past the gap the session takes, so Bob asked once, and Alice resent from the oldest
        assertEquals(1, net.mediator.posted.count { it.type == RatchetWire.TYPE_INIT && it.from == BOB })
        assertEquals(listOf("hi") + (1..RESEND_CAP).map { "m$it" }, chat.bob.textsFrom(chat.chatB, ALICE))
        chat.bob.releaseReceipts(chat.chatB, ALICE)
        assertEquals(RESEND_CAP, sent.count { chat.alice.statusOf(ALICE, it.id) == "DELIVERED" })
        assertEquals(GAP_QUEUE - RESEND_CAP, sent.count { chat.alice.statusOf(ALICE, it.id) == "SENT" })

        // And the pair works again, both ways
        chat.alice.send(chat.chatA, ALICE, "after")
        net.settle()
        chat.bob.send(chat.chatB, BOB, "reply")
        net.settle()
        assertEquals("after", chat.bob.textsFrom(chat.chatB, ALICE).last())
        assertEquals(listOf("reply"), chat.alice.textsFrom(chat.chatA, BOB))
        assertEquals(0, chat.bob.journalRows("PENDING"))
    }

    // groups

    @Test
    fun `a member who joins while two others are offline reaches them once their rosters name it, and every message arrives once`() = runTest {
        val net = network()
        val group = net.grouped(GA, GB, GC)
        val a = group.getValue(GA)
        val b = group.getValue(GB)
        val c = group.getValue(GC)
        b.online = false
        b.disconnect()
        c.online = false
        c.disconnect()

        // A adds D, and D (a new device) has the whole roster. Only A, whose roster names D, asks D for a session
        val d = net.peer("dev-GD", GD)
        d.seedGroup(GROUP, GD, GA, GB, GC)
        a.addMember(GROUP, GD, GA)
        a.sealer.peersAdded(GA, listOf(GD))
        d.sealer.peersAdded(GD, listOf(GA, GB, GC))
        d.connect()
        net.settle()
        // What the others say meanwhile, and what D says before it has a session with B and C
        val fromA = a.send(GROUP, GA, "from A")
        val fromD = d.send(GROUP, GD, "from D")
        net.settle()
        assertEquals(listOf("from A"), d.textsFrom(GROUP, GA))
        assertEquals(listOf("from D"), a.textsFrom(GROUP, GD))

        // B and C are back. Their rosters do not name D yet, so D's init is held, and A's frames arrive on the old sessions
        b.online = true
        c.online = true
        b.connect()
        c.connect()
        net.settle()
        assertEquals(net.trace(), listOf("from A"), b.textsFrom(GROUP, GA))
        assertEquals(listOf("from A"), c.textsFrom(GROUP, GA))
        assertEquals(0, b.sessionCount(GB, GD))
        assertEquals(0, c.sessionCount(GC, GD))

        // The rosters arrive: the held inits are applied, D gets its sessions, and what waited for them goes
        for (member in listOf(b to GB, c to GC)) {
            member.first.addMember(GROUP, GD, GA)
            member.first.sealer.peersAdded(member.second, listOf(GD))
        }
        net.settle()

        assertEquals(net.trace(), listOf("from D"), b.textsFrom(GROUP, GD))
        assertEquals(listOf("from D"), c.textsFrom(GROUP, GD))
        assertEquals(listOf("from D"), a.textsFrom(GROUP, GD))
        // And the group talks in every direction on what was made
        b.send(GROUP, GB, "from B")
        c.send(GROUP, GC, "from C")
        net.settle()
        for (member in listOf(a to GA, b to GB, c to GC, d to GD)) {
            val others = member.first.allMessages().filter { it.senderId != member.second }.map { it.senderId.takeLast(2) + ":" + it.content }.sorted()
            val expected = listOf("GA:from A", "GB:from B", "GC:from C", "GD:from D").filter { !it.startsWith(member.second.takeLast(2)) }
            assertEquals(member.second, expected, others)
        }
        assertTrue(listOf(a, b, c, d).all { it.journalRows("PENDING") == 0 })
        assertEquals("DELIVERED", a.statusOf(GA, fromA.id))
        assertEquals("DELIVERED", d.statusOf(GD, fromD.id))
    }

    @Test
    fun `a member removed while a message to it is in flight is sent nothing more, and what it sends back is dropped without an init`() = runTest {
        val net = network()
        val group = net.grouped(GA, GB, GC)
        val a = group.getValue(GA)
        val b = group.getValue(GB)
        val c = group.getValue(GC)
        c.online = false
        c.disconnect()

        // In flight: sealed for C and waiting at the mediator while C is away
        a.send(GROUP, GA, "before")
        net.settle()
        assertEquals(1, net.mediator.waiting(setOf(GC)))
        val toC = net.mediator.postedTo(GC).size

        // A removes C: the member row and C's sessions go together, as a removal does
        a.database.groupMemberDao().deleteMemberByDid(GROUP, GC)
        a.sealer.peersRemoved(GA, listOf(GC))
        a.send(GROUP, GA, "after")
        net.settle()

        assertEquals(toC, net.mediator.postedTo(GC).size)
        assertEquals(listOf("before", "after"), b.textsFrom(GROUP, GA))
        assertEquals(0, a.sessionCount(GA, GC))

        // C comes back: the frame that was in flight still opens, the later one never existed
        c.online = true
        c.connect()
        net.settle()
        assertEquals(listOf("before"), c.textsFrom(GROUP, GA))

        // C writes to the group. A has no session and no longer knows C: the frame is dropped, and no init goes to C
        val initsBefore = net.mediator.posted.count { it.type == RatchetWire.TYPE_INIT }
        c.send(GROUP, GC, "still here")
        net.settle()
        assertEquals(emptyList<String>(), a.textsFrom(GROUP, GC))
        assertEquals(initsBefore, net.mediator.posted.count { it.type == RatchetWire.TYPE_INIT })
        assertEquals(0, a.journalRows("PENDING"))
    }
}
