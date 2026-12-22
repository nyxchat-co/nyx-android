package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.repository.MessageControlOps
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.navia_core.DidCommMessage
import java.util.UUID

/**
 * A whistle thread moving to a new thread DID (`docs/protocols/whistles.md`, "Handshake messages"), over a source device
 * and an organisation device on the fake mediator of [RatchetPeersHarness]: the source runs the real
 * inbound pipeline, ratchet service, outbox and whistle handler, and its whistle account sends on a
 * link of its own. The organisation device stands for the browser and the gateway; it holds the old
 * thread DID `F`, the new ones `N` and `N2`, and seals what a browser would seal.
 *
 * What these cases are for is the source's half of the cut-over: the rebind is taken only inside the
 * ratchet from the thread's own DID, it moves everything that names the old DID in an order a redelivery
 * can finish, and afterwards nothing from the old DID is processed or answered.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RatchetWhistleRebindTest {

    private companion object {
        /** The source's whistle DID, the thread DID `F` and the new ones, and the directory's opener DID. */
        const val W = "did:peer:2.Ez6LSsource"
        const val F = "did:peer:2.Ez6LSthreadF"
        const val N = "did:peer:2.Ez6LSthreadN"
        const val N2 = "did:peer:2.Ez6LSthreadM"
        const val OPENER = "did:peer:2.Ez6LSopener"
        const val STRANGER = "did:peer:2.Ez6LSstranger"
        const val TYPE_CHAT = "https://example.org/protocols/basic/1.0/message"
        const val TYPE_REBIND = "https://didcomm.org/navia-whistle/2.0/thread-rebind"
        const val TYPE_CLOSE = "https://didcomm.org/navia-whistle/1.0/close"
    }

    private val networks = RatchetNetworks()

    @After
    fun tearDown() = networks.close()

    /** The source, the organisation, and the id of the thread on each side. */
    private class Scene(
        val net: RatchetNetwork,
        val source: RatchetPeer,
        val org: RatchetPeer,
        val chat: String,
        val orgChat: String,
        val whistles: WhistleRepositoryImpl,
    )

    /** A [ConversationDao] whose next [failures] writes of the participants throw, as a database that cannot take the write does. */
    private class FailingParticipantWrite(private val real: ConversationDao, var failures: Int) : ConversationDao by real {
        override suspend fun updateParticipants(conversationId: String, participants: String) {
            if (failures > 0) {
                failures--
                throw IllegalStateException("the write failed")
            }
            real.updateParticipants(conversationId, participants)
        }
    }

    private fun TestScope.network() = networks.open(this)

    /**
     * An accepted whistle: the source holds the organisation's bundle for [F] from the accept, writes
     * its first message, and the organisation has the session and the message. [participantWrites]
     * wraps the DAO the whistle repository writes the organisation participant through.
     */
    private suspend fun RatchetNetwork.whistle(participantWrites: (ConversationDao) -> ConversationDao = { it }): Scene {
        val source = peer("source", W)
        val org = peer("org", F, N, N2)
        val chat = source.seedWhistle(W, F)
        val orgChat = org.seedDirect(F, W)
        val whistles = source.handleWhistles(OPENER, participantWrites(source.database.conversationDao()))
        source.service.startOutbound(W, F, org.service.mintBundle(F))
        source.connect()
        source.send(chat, W, "first")
        settle()
        // The organisation device is the browser's gateway, which answers a whistle at once: its receipt is not held behind a reply
        org.releaseReceipts(orgChat, W)
        return Scene(this, source, org, chat, orgChat, whistles)
    }

    /** A frame the organisation device seals in its session from [from] to [to], as a browser seals it. */
    private suspend fun Scene.sealed(from: String, to: String, id: String, type: String, body: String): WireFrame {
        val frame = org.sealer.seal(DidCommMessage(id, type, body, from, listOf(to), null), from, to)
        return WireFrame(frame.id, from, to, frame.msgType, frame.body, net.clock.seconds, net.clock.nowMs)
    }

    /** The `thread-rebind` of `docs/protocols/whistles.md`, "Handshake messages", from [from], naming [newDid] and its [bundle]. */
    private suspend fun Scene.rebindFrame(newDid: String, bundle: PeerBundle, from: String = F): WireFrame {
        val body = JSONObject()
            .put("thread_did", newDid)
            .put("rk", bundle.encoded())
            .toString()
        return sealed(from, W, UUID.randomUUID().toString(), TYPE_REBIND, body)
    }

    /** A frame outside every session, as the mediator hands it over: a bare message of [type] from [from] to the whistle DID. */
    private fun Scene.bare(from: String, type: String, body: JSONObject): WireFrame = WireFrame(UUID.randomUUID().toString(), from, W, type, body.toString(), net.clock.seconds, net.clock.nowMs)

    private suspend fun Scene.conversation() = checkNotNull(source.database.conversationDao().getConversationById(chat))

    private suspend fun Scene.participants() = ConversationMapper.toDomainModel(conversation()).participants

    private suspend fun Scene.organisationDid() = participants().single { !it.isCurrentUser }.userId

    /** The (`sender_id`, `wire_sender_id`) of every stored message with [content] in the source's thread. */
    private fun Scene.senderColumns(content: String): List<Pair<String, String>> = source.database.openHelper.readableDatabase
        .query("SELECT sender_id, wire_sender_id FROM messages WHERE conversation_id = ? AND content = ?", arrayOf(chat, content)).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }

    /** The `reply_quote` JSON of the stored message with [content] in the source's thread. */
    private fun Scene.quoteOf(content: String): String? = source.database.openHelper.readableDatabase
        .query("SELECT reply_quote FROM messages WHERE conversation_id = ? AND content = ?", arrayOf(chat, content)).use { c ->
            check(c.moveToFirst()) { "no stored message with that content" }
            c.getString(0)
        }

    private suspend fun Scene.sessionIds(ours: String, peer: String) = source.database.ratchetDao().sessionsOf(ours, peer).map { it.sessionId }

    private suspend fun Scene.hasPeerRow(peer: String) = source.database.ratchetDao().getPeer(W, peer) != null

    /** The ciphertext of an outer ratchet frame. */
    private fun ciphertextOf(frame: WireFrame): String = String(checkNotNull(RatchetWire.ctOf(frame.body)))

    /** The ratchet frames the source's whistle account sent to [did]. */
    private fun Scene.sentTo(did: String) = net.mediator.postedTo(did, RatchetWire.TYPE_MSG).filter { it.from == W }

    // apply

    @Test
    fun `a rebind moves the pair, the organisation's messages and the participant, and owes the new DID a first frame and a resend`() = runTest {
        val scene = network().whistle()
        scene.org.send(scene.orgChat, F, "reply one")
        scene.net.settle()
        assertEquals(listOf(F to F), scene.senderColumns("reply one"))
        assertEquals(1, scene.source.sessionCount(W, F))
        // No flush runs, so what is owed stays in the database where the test can read it
        scene.source.disconnect()
        val bundle = scene.org.service.mintBundle(N)
        val framesToF = scene.sentTo(F).size

        scene.net.inject(scene.rebindFrame(N, bundle))
        scene.net.settle()

        assertEquals(N, scene.organisationDid())
        assertEquals(W, scene.participants().single { it.isCurrentUser }.userId)
        // Both columns: who the message is attributed to, and the DID its resend will come from
        assertEquals(listOf(N to N), scene.senderColumns("reply one"))
        // Our own message is ours still
        assertEquals(listOf(W to W), scene.senderColumns("first"))
        assertEquals(0, scene.source.sessionCount(W, F))
        assertFalse(scene.hasPeerRow(F))
        assertEquals(1, scene.source.sessionCount(W, N))
        val owed = scene.source.service.owedOf(W, N)!!
        assertTrue(owed.hello)
        assertTrue(owed.resend)
        assertEquals("the thread's link is asked for the owed first frame", listOf(W), scene.source.whistleWakes.distinct())
        // Nothing is said about it in the thread, and nothing has left yet for F or N
        assertEquals(listOf("first"), scene.source.textsFrom(scene.chat, W))
        assertEquals(listOf("reply one"), scene.source.textsFrom(scene.chat, N))
        assertEquals(framesToF, scene.sentTo(F).size)
        assertTrue(scene.sentTo(N).isEmpty())
        assertEquals(0, scene.source.journalRows("PENDING"))
    }

    @Test
    fun `a rebind is taken once, the same frame again or the same new DID in a frame of its own changes nothing and sends nothing`() = runTest {
        val scene = network().whistle()
        scene.source.disconnect()
        val bundle = scene.org.service.mintBundle(N)
        val frame = scene.rebindFrame(N, bundle)
        scene.net.inject(frame)
        scene.net.settle()
        val session = scene.sessionIds(W, N)
        val sent = scene.net.mediator.posted.count { it.from == W }

        // The mediator hands the frame over again, and a browser sends the identical rebind in a frame of its own
        scene.source.deliver(frame)
        scene.net.inject(scene.rebindFrame(N, bundle))
        scene.net.settle()

        assertEquals(N, scene.organisationDid())
        assertEquals(session, scene.sessionIds(W, N))
        assertEquals(sent, scene.net.mediator.posted.count { it.from == W })
        assertEquals(0, scene.source.journalRows("PENDING"))
    }

    @Test
    fun `a rebind interrupted before the participant was written moves nothing, and its redelivery applies all of it`() = runTest {
        lateinit var writes: FailingParticipantWrite
        val scene = network().whistle { real -> FailingParticipantWrite(real, failures = 1).also { writes = it } }
        scene.source.disconnect()
        scene.org.send(scene.orgChat, F, "reply one")
        scene.net.settle()
        val frame = scene.rebindFrame(N, scene.org.service.mintBundle(N))
        val sessionToF = scene.sessionIds(W, F)

        // The participant write fails: the ratchet step and the messages are undone with it
        scene.net.inject(frame)
        scene.net.settle()
        assertEquals("the participant still names the old DID", F, scene.organisationDid())
        assertEquals(1, scene.source.journalRows("PENDING"))
        assertEquals(0, scene.source.sessionCount(W, N))
        assertFalse(scene.hasPeerRow(N))
        assertEquals("the old pair is as it was", sessionToF, scene.sessionIds(W, F))
        assertEquals(listOf(F to F), scene.senderColumns("reply one"))
        assertTrue("nothing asked the link for a first frame", scene.source.whistleWakes.isEmpty())

        // The mediator delivers it again, as it does a frame that was never ACKed
        scene.source.deliver(frame)
        scene.net.settle()

        assertEquals("the write that failed was the only one", 0, writes.failures)
        assertEquals(N, scene.organisationDid())
        assertEquals(listOf(N to N), scene.senderColumns("reply one"))
        assertEquals(1, scene.source.sessionCount(W, N))
        assertEquals(0, scene.source.sessionCount(W, F))
        assertTrue(scene.source.service.owedOf(W, N)!!.hello)
        assertEquals(0, scene.source.journalRows("PENDING"))
    }

    @Test
    fun `a rebind that fails while the source is connected announces nothing, and what was sent and not delivered reaches the new DID after the redelivery`() = runTest {
        lateinit var writes: FailingParticipantWrite
        val scene = network().whistle { real -> FailingParticipantWrite(real, failures = 1).also { writes = it } }
        // The organisation is away: what the source writes now is sent and not delivered
        scene.org.online = false
        scene.source.send(scene.chat, W, "two")
        scene.net.settle()
        assertEquals("SENT", scene.source.messagesOf(scene.chat).single { it.content == "two" }.status)
        val frame = scene.rebindFrame(N, scene.org.service.mintBundle(N))

        // The participant write fails with the main socket up: no first frame and no resend may leave for N
        scene.net.inject(frame)
        scene.net.settle()
        assertEquals(F, scene.organisationDid())
        assertEquals(1, scene.source.journalRows("PENDING"))
        assertTrue(scene.sentTo(N).isEmpty())
        assertEquals(0, scene.source.sessionCount(W, N))

        scene.source.deliver(frame)
        scene.net.settle()

        // The first frame and the resend leave once the thread is on N, and the debt is gone
        assertEquals(N, scene.organisationDid())
        assertEquals(2, scene.sentTo(N).size)
        assertNull(scene.source.service.owedOf(W, N))
        scene.org.online = true
        scene.net.settle()
        assertEquals(listOf("first", "two"), scene.org.textsFrom(scene.orgChat, W))
        assertEquals(1, scene.org.sessionCount(N, W))
    }

    // refused

    @Test
    fun `a rebind that did not travel inside the ratchet changes nothing`() = runTest {
        val scene = network().whistle()
        val bundle = scene.org.service.mintBundle(N)
        val body = JSONObject().put("thread_did", N).put("rk", bundle.encoded())

        // The pipeline lets through only the types of its allow-list without the ratchet, and this is not one
        scene.net.inject(scene.bare(F, TYPE_REBIND, body))
        scene.net.settle()

        assertEquals(F, scene.organisationDid())
        assertEquals(1, scene.source.sessionCount(W, F))
        assertEquals(0, scene.source.sessionCount(W, N))
    }

    @Test
    fun `a rebind from a DID that is not the thread's organisation participant changes nothing`() = runTest {
        val scene = network().whistle()
        val bundle = scene.org.service.mintBundle(N)
        // A stranger with a session to the whistle DID of its own, which seals a rebind that names a DID it chose
        val stranger = scene.net.peer("stranger", STRANGER)
        stranger.service.startOutbound(STRANGER, W, scene.source.service.mintBundle(W))
        val body = JSONObject().put("thread_did", N).put("rk", bundle.encoded()).toString()
        val sealed = stranger.sealer.seal(DidCommMessage(UUID.randomUUID().toString(), TYPE_REBIND, body, STRANGER, listOf(W), null), STRANGER, W)

        scene.net.inject(WireFrame(sealed.id, STRANGER, W, sealed.msgType, sealed.body, scene.net.clock.seconds, scene.net.clock.nowMs))
        scene.net.settle()

        assertEquals(F, scene.organisationDid())
        assertEquals(1, scene.source.sessionCount(W, F))
        assertEquals(0, scene.source.sessionCount(W, N))
        assertFalse(scene.hasPeerRow(N))
    }

    @Test
    fun `a rebind naming the whistle DID, the old DID or the opener DID changes nothing, and the old lineage keeps working`() = runTest {
        val scene = network().whistle()
        for (named in listOf(W, F, OPENER)) {
            scene.net.inject(scene.rebindFrame(named, scene.org.service.mintBundle(F)))
        }
        scene.net.settle()
        assertEquals(F, scene.organisationDid())
        assertEquals(1, scene.source.sessionCount(W, F))

        scene.org.send(scene.orgChat, F, "still here")
        scene.net.settle()

        assertEquals(listOf("still here"), scene.source.textsFrom(scene.chat, F))
    }

    @Test
    fun `a rebind for a thread that is closed changes nothing`() = runTest {
        val scene = network().whistle()
        scene.source.database.conversationDao().updateStatus(scene.chat, ConversationStatus.CLOSED.name)

        scene.net.inject(scene.rebindFrame(N, scene.org.service.mintBundle(N)))
        scene.net.settle()

        assertEquals(F, scene.organisationDid())
        assertEquals(0, scene.source.sessionCount(W, N))
    }

    // after the switch

    @Test
    fun `after the switch a frame, an init and a rebind from the old DID are dropped and nothing is sent to it`() = runTest {
        val scene = network().whistle()
        scene.net.inject(scene.rebindFrame(N, scene.org.service.mintBundle(N)))
        scene.net.settle()
        assertEquals(N, scene.organisationDid())
        val postedToF = scene.net.mediator.posted.count { it.to == F }

        // The old session on the organisation's side is still there: a message, an init and another rebind from F
        scene.org.send(scene.orgChat, F, "late reply")
        val init = JSONObject(scene.org.service.buildInit(F, W, InitReason.NEW)!!)
        scene.net.inject(WireFrame(init.getString("id"), F, W, RatchetWire.TYPE_INIT, init.getJSONObject("body").toString(), scene.net.clock.seconds, scene.net.clock.nowMs))
        scene.net.inject(scene.rebindFrame(N2, scene.org.service.mintBundle(N2)))
        scene.net.settle()

        // Dropped: not stored, no session or peer for F, the participant did not move, and nothing was answered
        assertTrue(scene.source.textsFrom(scene.chat, F).isEmpty())
        assertTrue(scene.source.textsFrom(scene.chat, N).none { it == "late reply" })
        assertEquals(0, scene.source.sessionCount(W, F))
        assertFalse(scene.hasPeerRow(F))
        assertEquals(0, scene.source.sessionCount(W, N2))
        assertEquals(N, scene.organisationDid())
        assertEquals("no init and no frame of any kind left for the old DID", postedToF, scene.net.mediator.posted.count { it.to == F })
        assertEquals(0, scene.source.journalRows("PENDING"))
    }

    @Test
    fun `a thread that moved can move again from its new DID`() = runTest {
        val scene = network().whistle()
        scene.net.inject(scene.rebindFrame(N, scene.org.service.mintBundle(N)))
        scene.net.settle()
        // The first frame to N reached the organisation, which has its session with the source now
        assertEquals(1, scene.org.sessionCount(N, W))

        scene.net.inject(scene.rebindFrame(N2, scene.org.service.mintBundle(N2), from = N))
        scene.net.settle()

        assertEquals(N2, scene.organisationDid())
        assertEquals(0, scene.source.sessionCount(W, N))
        assertEquals(1, scene.source.sessionCount(W, N2))
        assertFalse(scene.hasPeerRow(N))
    }

    // the round trip

    @Test
    fun `the first frame to the new DID is a pre-key message, and what was sent and not delivered follows it, stored once`() = runTest {
        val scene = network().whistle()
        scene.org.send(scene.orgChat, F, "reply one")
        scene.net.settle()
        // The organisation is away: what the source writes now is sent and not delivered
        scene.org.online = false
        scene.source.send(scene.chat, W, "two")
        scene.net.settle()
        assertEquals("SENT", scene.source.messagesOf(scene.chat).single { it.content == "two" }.status)
        val framesToF = scene.sentTo(F).size

        scene.net.inject(scene.rebindFrame(N, scene.org.service.mintBundle(N)))
        scene.net.settle()

        // Nothing more for F; to N the pre-key message, then the resend of "two" under its own id
        assertEquals(framesToF, scene.sentTo(F).size)
        val toN = scene.sentTo(N)
        assertEquals(2, toN.size)
        assertTrue(ciphertextOf(toN.first()).startsWith("PK|"))
        assertNull(scene.source.service.owedOf(W, N))

        // The organisation comes back: the frame for the old DID and the resend arrive, and the text is stored once
        scene.org.online = true
        scene.net.settle()
        assertEquals(listOf("first", "two"), scene.org.textsFrom(scene.orgChat, W))
        assertEquals(1, scene.org.sessionCount(N, W))
        assertTrue(scene.org.handled.any { it.optString("type") == RatchetWire.TYPE_HELLO && it.optString("from") == W })
    }

    @Test
    fun `an organisation resend from the new DID of an id stored under the old one is not stored twice`() = runTest {
        val scene = network().whistle()
        scene.org.send(scene.orgChat, F, "reply one")
        scene.net.settle()
        val wireId = scene.source.messagesOf(scene.chat).single { it.content == "reply one" }.wireId
        scene.net.inject(scene.rebindFrame(N, scene.org.service.mintBundle(N)))
        scene.net.settle()

        // After the confirm the browser resends what the source may not have: the same id, now from N
        scene.net.inject(scene.sealed(N, W, wireId, TYPE_CHAT, "reply one"))
        scene.net.settle()

        assertEquals(listOf(N to N), scene.senderColumns("reply one"))
        // A message the source never had is stored, under N
        scene.net.inject(scene.sealed(N, W, UUID.randomUUID().toString(), TYPE_CHAT, "reply two"))
        scene.net.settle()
        assertEquals(listOf(N to N), scene.senderColumns("reply two"))
    }

    @Test
    fun `a message queued before the rebind, while the link was down, is sent to the new DID once the link is up`() = runTest {
        val scene = network().whistle()
        scene.source.whistleLinksUp = false
        scene.source.send(scene.chat, W, "queued")
        assertEquals("SENDING", scene.source.messagesOf(scene.chat).single { it.content == "queued" }.status)
        val framesToF = scene.sentTo(F).size

        scene.net.inject(scene.rebindFrame(N, scene.org.service.mintBundle(N)))
        scene.net.settle()
        // The link is down: the owed frames wait for it
        assertTrue(scene.sentTo(N).isEmpty())
        assertNotNull(scene.source.service.owedOf(W, N))

        scene.source.whistleLinksUp = true
        scene.source.connect()
        scene.net.settle()

        assertEquals("nothing went to the old DID", framesToF, scene.sentTo(F).size)
        assertTrue(scene.sentTo(N).isNotEmpty())
        assertEquals(listOf("first", "queued"), scene.org.textsFrom(scene.orgChat, W))
        assertEquals("SENT", scene.source.messagesOf(scene.chat).single { it.content == "queued" }.status)
    }

    @Test
    fun `a message the source deleted before the rebind stays stopped when the organisation resends it from the new DID`() = runTest {
        val scene = network().whistle()
        scene.org.send(scene.orgChat, F, "reply one")
        scene.net.settle()
        val wireId = scene.source.messagesOf(scene.chat).single { it.content == "reply one" }.wireId
        // Delete for me: the row goes and a tombstone is written under the DID it travelled under
        val dao = scene.source.database.messageDao()
        MessageControlOps.removeRow(dao, checkNotNull(dao.findBySenderAndWireId(F, wireId)), scene.net.clock.nowMs)
        assertTrue(dao.isTombstoned(F, wireId, scene.net.clock.nowMs))

        scene.net.inject(scene.rebindFrame(N, scene.org.service.mintBundle(N)))
        scene.net.settle()
        assertTrue("the tombstone moved with the thread", dao.isTombstoned(N, wireId, scene.net.clock.nowMs))
        assertFalse(dao.isTombstoned(F, wireId, scene.net.clock.nowMs))

        // The gateway resends every text it has no `delivered` for, from the new DID and under the same id
        scene.net.inject(scene.sealed(N, W, wireId, TYPE_CHAT, "reply one"))
        scene.net.settle()

        assertTrue("nothing stored, so nothing to notify", scene.senderColumns("reply one").isEmpty())
        // A message that was not deleted still gets in
        scene.net.inject(scene.sealed(N, W, UUID.randomUUID().toString(), TYPE_CHAT, "reply two"))
        scene.net.settle()
        assertEquals(listOf(N to N), scene.senderColumns("reply two"))
    }

    @Test
    fun `a quote of the organisation's message names the new DID after the rebind, and deleting the original still clears the snippet`() = runTest {
        val scene = network().whistle()
        scene.org.send(scene.orgChat, F, "reply one")
        scene.net.settle()
        val wireId = scene.source.messagesOf(scene.chat).single { it.content == "reply one" }.wireId
        scene.source.send(scene.chat, W, "my answer", replyTo = ReplyTo(wireId, F, ReplyKind.TEXT, "reply one"))
        scene.net.settle()
        assertEquals(F, ReplyToCodec.decode(scene.quoteOf("my answer"))?.senderId)

        scene.net.inject(scene.rebindFrame(N, scene.org.service.mintBundle(N)))
        scene.net.settle()

        // The quote finds the original again, which is filed under N
        val quote = checkNotNull(ReplyToCodec.decode(scene.quoteOf("my answer")))
        assertEquals(N, quote.senderId)
        assertEquals(wireId, quote.id)
        assertEquals("reply one", quote.text)
        val dao = scene.source.database.messageDao()
        val original = checkNotNull(dao.findBySenderAndWireId(quote.senderId, quote.id))

        // Deleting the original reaches the quote, which the rewrite skipped while it named the old DID
        MessageControlOps.removeRow(dao, original, scene.net.clock.nowMs)
        val cleared = checkNotNull(ReplyToCodec.decode(scene.quoteOf("my answer")))
        assertNull(cleared.text)
        assertEquals(N, cleared.senderId)
    }

    // the owed first frame

    @Test
    fun `with the link down at the rebind, the first frame and the resend stay owed and leave when the link comes up`() = runTest {
        val scene = network().whistle()
        scene.org.online = false
        scene.source.send(scene.chat, W, "two")
        scene.net.settle()
        assertEquals("SENT", scene.source.messagesOf(scene.chat).single { it.content == "two" }.status)
        scene.source.whistleLinksUp = false

        // The main socket is up and serves the pair at once, but the link cannot carry anything
        scene.net.inject(scene.rebindFrame(N, scene.org.service.mintBundle(N)))
        scene.net.settle()

        val owed = scene.source.service.owedOf(W, N)!!
        assertTrue(owed.hello)
        assertTrue("a resend that could not leave is still owed", owed.resend)
        assertTrue(scene.sentTo(N).isEmpty())

        // The link authenticates: its own pass serves the pair, and the main socket is not needed for it
        scene.source.disconnect()
        scene.source.whistleLinksUp = true
        scene.whistles.onLinkUp(W)
        scene.net.settle()

        assertEquals(2, scene.sentTo(N).size)
        assertNull(scene.source.service.owedOf(W, N))
        scene.org.online = true
        scene.net.settle()
        assertEquals(listOf("first", "two"), scene.org.textsFrom(scene.orgChat, W))
    }

    @Test
    fun `with the main socket down and the link up, the link's own pass sends the first frame and the resend`() = runTest {
        val scene = network().whistle()
        scene.org.online = false
        scene.source.send(scene.chat, W, "two")
        scene.net.settle()
        scene.source.disconnect()
        scene.source.whistleWakes.clear()

        scene.net.inject(scene.rebindFrame(N, scene.org.service.mintBundle(N)))
        scene.net.settle()

        // Nothing serves the pair on the main socket, and the link is asked for it
        assertEquals(listOf(W), scene.source.whistleWakes.distinct())
        assertTrue(scene.sentTo(N).isEmpty())
        assertTrue(scene.source.service.owedOf(W, N)!!.resend)

        // What the link does when it is asked while it is up
        scene.whistles.onLinkUp(W)
        scene.net.settle()

        assertEquals(2, scene.sentTo(N).size)
        assertNull(scene.source.service.owedOf(W, N))
        scene.org.online = true
        scene.net.settle()
        assertEquals(listOf("first", "two"), scene.org.textsFrom(scene.orgChat, W))
        assertEquals(1, scene.org.sessionCount(N, W))
    }

    // the opener's close

    @Test
    fun `after the switch an opener close that names the new DID closes the thread, and one that names the old one does not`() = runTest {
        val scene = network().whistle()
        scene.net.inject(scene.rebindFrame(N, scene.org.service.mintBundle(N)))
        scene.net.settle()
        fun close(threadDid: String) = scene.bare(
            OPENER,
            TYPE_CLOSE,
            JSONObject().put("org_id", WHISTLE_ORG_ID).put("thread_did", threadDid).put("reason", "resolved"),
        )

        scene.net.inject(close(F))
        scene.net.settle()
        assertEquals(ConversationStatus.ACTIVE.name, scene.conversation().status)

        scene.net.inject(close(N))
        scene.net.settle()
        assertEquals(ConversationStatus.CLOSED.name, scene.conversation().status)
    }
}
