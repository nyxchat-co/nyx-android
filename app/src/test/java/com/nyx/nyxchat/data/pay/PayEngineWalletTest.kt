package com.nyx.nyxchat.data.pay

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.domain.pay.ActiveChat
import com.nyx.nyxchat.domain.pay.ActiveChats
import com.nyx.nyxchat.domain.pay.ContractCrypto
import com.nyx.nyxchat.domain.pay.FundItem
import com.nyx.nyxchat.domain.pay.FundReply
import com.nyx.nyxchat.domain.pay.FundedMark
import com.nyx.nyxchat.domain.pay.IssueReply
import com.nyx.nyxchat.domain.pay.LATE_DECEMBER
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.MemoryState
import com.nyx.nyxchat.domain.pay.ParkedStore
import com.nyx.nyxchat.domain.pay.Pauses
import com.nyx.nyxchat.domain.pay.PayEngine
import com.nyx.nyxchat.domain.pay.PayEpoch
import com.nyx.nyxchat.domain.pay.PayParking
import com.nyx.nyxchat.domain.pay.ScriptedFunds
import com.nyx.nyxchat.domain.pay.ScriptedIssuer
import com.nyx.nyxchat.domain.pay.engineOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The payment engine over the real wallet tables of the encrypted database (here in memory), with an issuer and a mediator that answer as scripted. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class PayEngineWalletTest {
    private val databases = mutableListOf<TestAppDatabase>()
    private val signed = IssueReply.Signed(ByteArray(8))

    @After
    fun tearDown() = databases.forEach { it.close() }

    private fun newWallet(): RoomPayWallet {
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
        databases += database
        return RoomPayWallet(database.payDao())
    }

    private suspend fun RoomPayWallet.give(epoch: String, count: Int) = settleIssue(epoch, List(count) { "seed-$epoch-$it".toByteArray() })

    private class Case(val name: String, val replies: List<IssueReply>, val tokens: Int, val posts: Int, val pauses: List<Long>, val lapsed: Boolean, val pending: Boolean)

    @Test
    fun `what the issuer answers decides what the wallet and the flags end with`() = runTest {
        listOf(
            Case("signed", listOf(signed), tokens = 4, posts = 1, pauses = emptyList(), lapsed = false, pending = false),
            Case("rate limited once, then signed a minute later", listOf(IssueReply.Refused("rate_limited"), signed), 4, 2, listOf(PayEngine.RATE_LIMIT_WAIT_MS), false, false),
            Case("already issued: the epoch is left alone", listOf(IssueReply.Refused("already_issued")), 0, 1, emptyList(), false, false),
            Case("not entitled: lapsed, the blinded batch kept", listOf(IssueReply.Refused("not_entitled")), 0, 1, emptyList(), true, true),
            Case("unreachable: the blinded batch kept", listOf(IssueReply.Unreachable), 0, 1, emptyList(), false, true),
        ).forEach { case ->
            val wallet = newWallet()
            val issuer = ScriptedIssuer(*case.replies.toTypedArray())
            val pauses = Pauses()
            val state = MemoryState()

            engineOf(wallet = wallet, state = state, issuer = issuer, pauses = pauses).ensureIssued()

            assertEquals(case.name, case.tokens, wallet.tokenCount("2026-12"))
            assertEquals(case.name, case.posts, issuer.requests.size)
            assertEquals(case.name, case.pauses, pauses.taken)
            assertEquals(case.name, case.lapsed, state.lapsed)
            assertEquals(case.name, case.pending, wallet.pending("2026-12") != null)
        }
    }

    @Test
    fun `the marks of a deleted chat and of a closed mailbox are forgotten, those of other chats stay`() = runTest {
        val wallet = newWallet()
        wallet.recordFunded("peer-gone", MarkKind.IN, "2026-12")
        wallet.recordFunded("peer-kept", MarkKind.IN, "2026-12")
        wallet.settleFund(
            wallet.run {
                give("2026-12", 2)
                reserve("2026-12", MarkKind.IN, listOf("peer-box")).single().id
            },
            "peer-box",
            MarkKind.IN,
            "2026-12",
            spent = true,
            via = "box",
        )
        wallet.recordFunded("box", MarkKind.IN, "2026-12")

        wallet.forgetMarks(listOf("peer-gone"))
        assertEquals(setOf("peer-kept", "peer-box", "box"), wallet.funded("2026-12").map { it.did }.toSet())

        wallet.forgetMarksVia("box")
        assertEquals(setOf("peer-kept"), wallet.funded("2026-12").map { it.did }.toSet())
    }

    @Test
    fun `the mark of an invite is a chat's once it is kept, and a mailbox's is left alone`() = runTest {
        val wallet = newWallet()
        wallet.give("2026-12", 2)
        wallet.reserve("2026-12", MarkKind.IN, listOf("invite", "peer")).forEach {
            wallet.settleFund(it.id, it.did, MarkKind.IN, "2026-12", spent = true, via = if (it.did == "invite") FundedMark.INVITE else "box")
        }

        listOf("invite", "peer").forEach { wallet.keepInviteMark(it) }

        assertEquals(mapOf("invite" to null, "peer" to "box"), wallet.funded("2026-12").associate { it.did to it.via })
    }

    @Test
    fun `a first activation issues at once and a renewal waits up to six hours`() = runTest {
        val first = Pauses()
        engineOf(wallet = newWallet(), pauses = first).ensureIssued()

        val renewing = newWallet().apply { give("2026-12", 2) }
        val renewal = Pauses()
        engineOf(wallet = renewing, pauses = renewal, now = LATE_DECEMBER).ensureIssued()

        assertTrue(first.taken.isEmpty())
        assertEquals(1, renewal.taken.size)
        assertTrue(renewal.taken.single() in 0 until PayEngine.RENEWAL_SPREAD_MS)
        assertEquals(4, renewing.tokenCount("2027-01"))
    }

    @Test
    fun `after a crash before the answer the same bytes are posted again and nothing is blinded twice`() = runTest {
        val wallet = newWallet()
        val state = MemoryState()
        val lost = ScriptedIssuer(IssueReply.Unreachable)
        engineOf(wallet = wallet, state = state, issuer = lost).ensureIssued()

        val crypto = ContractCrypto()
        val retried = ScriptedIssuer(signed)
        engineOf(wallet = wallet, state = state, crypto = crypto, issuer = retried).ensureIssued()

        assertArrayEquals(lost.requests.single(), retried.requests.single())
        assertEquals(0, crypto.blinds)
        assertEquals(4, wallet.tokenCount("2026-12"))
        assertEquals(null, wallet.pending("2026-12"))
    }

    @Test
    fun `a fund spends a real token and marks the DID, and with no token the chat is parked and stays so across a restart`() = runTest {
        val wallet = newWallet().apply { give("2026-12", 1) }
        val store = object : ParkedStore {
            override suspend fun load() = wallet.parkedChats()

            override suspend fun save(did: String, parked: Boolean) = wallet.setParked(did, parked)
        }
        val parking = PayParking(store)
        val engine = engineOf(wallet = wallet, funds = ScriptedFunds(), parking = parking)

        val paid = engine.fund(listOf("did:bob"), MarkKind.IN, ownDid = null, group = false)
        val unpaid = engine.fund(listOf("did:carol"), MarkKind.IN, ownDid = null, group = false)

        assertEquals(setOf("did:bob"), paid.funded)
        assertTrue(wallet.isFunded("did:bob", MarkKind.IN, "2026-12"))
        assertEquals(0, wallet.reserve("2026-12", MarkKind.IN, listOf("did:other")).size)
        assertEquals(setOf("did:carol"), unpaid.noToken)
        assertEquals(setOf("did:carol"), PayParking(store).also { it.restore() }.needsSubscription.value)

        val restarted = PayParking(store)
        restarted.inboundFrom("did:carol")
        assertTrue(PayParking(store).also { it.restore() }.needsSubscription.value.isEmpty())
    }

    @Test
    fun `in the real tables a lost answer keeps the token for its DID, and spent then counts as marked only for that DID`() = runTest {
        val wallet = newWallet().apply { give("2026-12", 2) }
        val lost = ScriptedFunds().apply { reply = { FundReply.Unavailable } }
        engineOf(wallet = wallet, funds = lost).fund(listOf("did:bob"), MarkKind.IN, null, false)

        val again = engineOf(wallet = wallet, funds = ScriptedFunds(word = "spent")).fund(listOf("did:bob"), MarkKind.IN, null, false)
        val first = engineOf(wallet = wallet, funds = ScriptedFunds().apply { reply = { items -> FundReply.Results(items.map { "spent" }) } }).fund(listOf("did:carol"), MarkKind.IN, null, false)

        assertEquals(setOf("did:bob"), again.funded)
        assertTrue(wallet.isFunded("did:bob", MarkKind.IN, "2026-12"))
        assertEquals(emptySet<String>(), first.funded)
        assertTrue(!wallet.isFunded("did:carol", MarkKind.IN, "2026-12"))
        assertEquals(emptyList<Any>(), wallet.reserve("2026-12", MarkKind.IN, listOf("did:dave")))
    }

    @Test
    fun `a token written to one link is never written to another, whatever was answered`() = runTest {
        val answers = listOf("ok", "already", "spent", "invalid", "gone").map { word -> word to { items: List<FundItem> -> FundReply.Results(items.map { word }) } } + ("no answer" to { _: List<FundItem> -> FundReply.Unavailable })
        answers.forEach { (answer, reply) ->
            val wallet = newWallet().apply { give("2026-12", 40) }
            val funds = ScriptedFunds(mailboxes = setOf("box-1", "box-2")).apply { this.reply = reply }
            // A new engine for each, as after a restart; the chat of "peer" moves from the main socket to the first mailbox
            listOf(null to "peer", "box-1" to "peer", "box-2" to "peer-2", null to "peer-3", "box-1" to "peer-4").forEach { (own, peer) ->
                engineOf(wallet = wallet, funds = funds).fund(listOf(peer), MarkKind.IN, own, group = false)
            }

            val linksOfToken = funds.frames.zip(funds.vias).flatMap { (items, via) -> items.map { String(it.token) to via } }.groupBy({ it.first }, { it.second })
            assertEquals(answer, emptyMap<String, Any>(), linksOfToken.filterValues { it.distinct().size > 1 })
        }
    }

    @Test
    fun `in the last week the marks of the chats that are still in use are set for the next month, the latest chat first, once, after a wait`() = runTest {
        val wallet = newWallet().apply { give("2026-12", 3) }
        listOf("did:quiet", "did:me", "did:bob").forEach { wallet.recordFunded(it, MarkKind.IN, "2026-12") }
        val funds = ScriptedFunds()
        val pauses = Pauses()
        val chats = ActiveChats { since -> listOf(ActiveChat("did:me", listOf("did:bob"))).also { assertTrue(since <= PayEpoch.startMillis("2026-12")) } }
        val engine = engineOf(wallet = wallet, funds = funds, now = LATE_DECEMBER, pauses = pauses, chats = chats)

        engine.run()
        engine.run()

        val frame = funds.frames.single()
        assertEquals(listOf("did:me", "did:bob"), frame.map { it.did })
        assertTrue(frame.all { String(it.token).contains("2027-01") })
        assertTrue(wallet.isFunded("did:bob", MarkKind.IN, "2027-01"))
        assertTrue(pauses.taken.all { it in 0 until PayEngine.RENEWAL_SPREAD_MS })
    }
}
