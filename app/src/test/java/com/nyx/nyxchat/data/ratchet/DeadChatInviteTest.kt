package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.repository.ContactVerificationRepositoryImpl
import com.nyx.nyxchat.domain.control.ContactMergeCodec
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InviteVerificationCodec
import com.nyx.nyxchat.domain.control.KnownTags
import com.nyx.nyxchat.domain.control.VerifiedVia
import com.nyx.nyxchat.domain.control.handler.IncomingContactMergeHandler
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.invite.usecase.ProcessInviteAcceptUseCase
import com.nyx.nyxchat.domain.invite.usecase.RecogniseCodeUseCase
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A chat that a restore left dead (the backup is older than a move of the contact, or of both), and a new invite between the
 * same two people: over two app instances with the real databases, ratchet service and outbox, an archive that went through the
 * real exporter and importer, and the real steps of the invite that look for a chat of the same person.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DeadChatInviteTest {

    private enum class Moved { CONTACT, BOTH }

    private enum class Channel { QR_OR_LINK, WORD_CODE }

    private companion object {
        const val ALICE_MOVED = "did:peer:2.EzAliceMoved"
        const val BOB_MOVED = "did:peer:2.EzBobMoved"
        const val CODE = "did:peer:2.EzInviteCode"
        const val SCAN = "did:peer:2.EzFreshScan"
        const val NONCE = "9f86d081884c7d659a2feaa0c55ad015"
        val PAIR: String = Base64Url.encode(ByteArray(32) { 1 })
        val NEW_PAIR: String = Base64Url.encode(ByteArray(32) { 2 })
    }

    private val networks = RatchetNetworks()

    @After
    fun tearDown() = networks.close()

    /** Alice restored from an archive older than the move: her chat names a DID of Bob's that is gone. */
    private data class Dead(val net: RatchetNetwork, val alice: RatchetPeer, val bob: RatchetPeer, val chatA: String, val chatB: String)

    private suspend fun RatchetPeer.edit(chat: String, pair: String? = null, via: String? = null, ours: String? = null, peer: String? = null) {
        val row = database.conversationDao().getConversationById(chat)!!
        val participants = ConversationMapper.toDomainModel(row).participants.map { it.copy(userId = (if (it.isCurrentUser) ours else peer) ?: it.userId) }
        database.conversationDao().updateParticipants(chat, ConversationMapper.serializeParticipants(participants))
        database.openHelper.writableDatabase.execSQL("UPDATE conversations SET pair_secret = ?, verified_via = ?, verified_at = 1 WHERE id = ?", arrayOf(pair ?: row.pairSecret, via ?: row.verifiedVia, chat))
    }

    /** Alice and Bob in a chat that both have verified in person. */
    private suspend fun RatchetNetwork.paired(): Chat = chatting().also { chat ->
        chat.alice.edit(chat.chatA, pair = PAIR, via = VerifiedVia.SCAN)
        chat.bob.edit(chat.chatB, pair = PAIR, via = VerifiedVia.SCAN)
    }

    private suspend fun RatchetPeer.stateOf(chat: String) = database.conversationDao().getConversationById(chat) to messagesOf(chat)

    private suspend fun TestScope.dead(moved: Moved): Dead {
        val net = networks.open(this)
        val chat = net.paired()
        val archive = net.backupOf(chat.alice)
        chat.alice.online = false
        chat.alice.disconnect()

        val aliceNow = if (moved == Moved.BOTH) ALICE_MOVED else ALICE
        chat.bob.edit(chat.chatB, ours = BOB_MOVED, peer = aliceNow)
        chat.bob.service.startOutbound(BOB_MOVED, aliceNow, chat.alice.service.mintBundle(aliceNow))
        chat.bob.ownDids += BOB_MOVED
        chat.bob.ownDids -= BOB

        val restored = net.restoredFrom(archive, "alice2", ALICE)
        restored.connect()
        net.settle()
        return Dead(net, restored, chat.bob, chat.chatA, chat.chatB)
    }

    private fun RatchetPeer.verification(invites: InviteRepository = mock()) = ContactVerificationRepositoryImpl(
        database.conversationDao(),
        database.contactDao(),
        database.messageControlOutboxDao(),
        database.ratchetDao(),
        transaction,
        mock(),
        mock { onBlocking { oweRatchetResend(any(), any()) } doSuspendableAnswer { service.oweResend(it.getArgument(0), it.getArgument(1)) } },
        messages,
        { invites },
    ) { 1_000L }

    /** The whole invite between [owner], who shows the code, and [scanner]; false when the scan ended at a chat that is already there and sent nothing. */
    private suspend fun invite(net: RatchetNetwork, owner: RatchetPeer, scanner: RatchetPeer, channel: Channel): Boolean {
        val published = owner.verification().knownTags(CODE, NONCE)
        if (channel == Channel.QR_OR_LINK) {
            val invites = mock<InviteRepository> {
                onBlocking { pendingInviteDids() } doReturn emptyList()
                onBlocking { fetchKnownTags(any(), any(), any()) } doReturn KnownTags.of(KnownTags.build(published))
            }
            if (RecogniseCodeUseCase(scanner.verification(), invites)(CODE, NONCE, SCAN) != null) return false
        }
        owner.ownDids += CODE
        scanner.ownDids += SCAN
        val asked = scanner.seedDirect(SCAN, CODE)
        scanner.database.conversationDao().let { it.insertConversation(it.getConversationById(asked)!!.copy(status = "PENDING")) }
        // The INVITE-ACCEPT travels in the ratchet, so both have a session once it is read
        owner.service.startOutbound(CODE, SCAN, scanner.service.mintBundle(SCAN))
        scanner.service.startOutbound(SCAN, CODE, owner.service.mintBundle(CODE))
        owner.edit(owner.seedDirect(CODE, SCAN), pair = NEW_PAIR)

        val body = JSONObject().put("nonce", NONCE).put("ime", "Contact").put(InviteVerificationCodec.FIELD_PAIR, NEW_PAIR)
        if (channel == Channel.WORD_CODE) body.put(InviteVerificationCodec.FIELD_KNOWN, Base64Url.encode(KnownTags.build(published)))
        val accept = JSONObject().put("type", DidCommTypes.INVITE_ACCEPT).put("from", CODE).put("to", JSONArray().put(SCAN)).put("body", body)
        ProcessInviteAcceptUseCase(scanner.messages, mock(), scanner.verification(), mock(), mock(), mock())(accept.toString())

        for (row in scanner.database.messageControlOutboxDao().getAll()) {
            if (row.kind != ControlOutboxKind.MERGE.name || row.recipientDid !in owner.ownDids) continue
            val from = scanner.messages.getConversationById(row.conversationId)!!.participants.first { it.isCurrentUser }.userId
            val frame = ContactMergeCodec.frameOf(ContactMergeCodec.parse(JSONObject(row.payload!!))!!, from, row.recipientDid)
            IncomingContactMergeHandler(ControlFrameSender(owner.messages, owner.groups), owner.verification()).handleMessage(frame)
        }
        net.settle()
        return true
    }

    private suspend fun RatchetPeer.chats() = database.conversationDao().getActiveDirectConversations().map { it.id }

    private suspend fun RatchetPeer.write(chat: String, text: String) {
        val own = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(chat)!!).participants.first { it.isCurrentUser }.userId
        send(chat, own, text)
    }

    @Test
    fun `a new invite after a restore gives both people one new chat that works, and leaves the dead one as it is`() = runTest {
        val failures = mutableListOf<String>()
        for (moved in Moved.entries) {
            for (channel in Channel.entries) {
                for (restoredShows in listOf(true, false)) {
                    val (net, alice, bob, chatA, chatB) = dead(moved)
                    val old = listOf(alice.stateOf(chatA), bob.stateOf(chatB))
                    fun postedToTheOldChat() = listOf(ALICE, ALICE_MOVED, BOB, BOB_MOVED).sumOf { net.mediator.postedTo(it).size }
                    val posted = postedToTheOldChat()
                    val (owner, scanner) = if (restoredShows) alice to bob else bob to alice

                    val sent = invite(net, owner, scanner, channel)
                    val newA = (alice.chats() - chatA).singleOrNull()
                    val newB = (bob.chats() - chatB).singleOrNull()
                    if (newA != null) alice.write(newA, "from alice")
                    net.settle()
                    if (newB != null) bob.write(newB, "from bob")
                    net.settle()

                    val got = listOf(alice to newA, bob to newB).map { (peer, chat) -> chat?.let(peer::messagesOf)?.map { it.content } }
                    val verified = listOf(alice to newA, bob to newB).map { (peer, chat) -> chat?.let { peer.stateOf(it).first?.verifiedVia } }
                    val kept = listOf(alice.stateOf(chatA), bob.stateOf(chatB)) == old && postedToTheOldChat() == posted
                    if (!sent || !kept || got != List(2) { listOf("from alice", "from bob") } || VerifiedVia.SCAN in verified) {
                        failures += "moved=$moved channel=$channel restoredShows=$restoredShows: invite sent=$sent, old chats kept=$kept, new chats hold $got, verified $verified"
                    }
                }
            }
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun `a code of a contact whose chat works gives no second chat`() = runTest {
        for (channel in Channel.entries) {
            for (aliceShows in listOf(true, false)) {
                val net = networks.open(this)
                val chat = net.paired()
                val (owner, scanner) = if (aliceShows) chat.alice to chat.bob else chat.bob to chat.alice

                assertEquals("a QR or link code sends nothing", channel == Channel.WORD_CODE, invite(net, owner, scanner, channel))

                assertEquals(listOf(chat.chatA) to listOf(chat.chatB), chat.alice.chats() to chat.bob.chats())
                chat.alice.write(chat.chatA, "again")
                net.settle()
                assertEquals("again", chat.bob.messagesOf(chat.chatB).last().content)
            }
        }
    }

    @Test
    fun `a code scanned after a restore and before the contact has answered makes a second chat, and one scanned later does not`() = runTest {
        val net = networks.open(this)
        val chat = net.paired()
        val archive = net.backupOf(chat.alice)
        chat.alice.online = false
        chat.alice.disconnect()
        chat.bob.online = false
        val restored = net.restoredFrom(archive, "alice2", ALICE)
        restored.connect()

        assertTrue(invite(net, chat.bob, restored, Channel.QR_OR_LINK))
        chat.bob.online = true
        net.settle()

        assertEquals(2 to 2, restored.chats().size to chat.bob.chats().size)
        chat.bob.write(chat.chatB, "still here")
        net.settle()
        assertEquals("still here", restored.messagesOf(chat.chatA).last().content)
        assertFalse(invite(net, chat.bob, restored, Channel.QR_OR_LINK))
    }
}
