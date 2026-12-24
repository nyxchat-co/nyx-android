package com.nyx.nyxchat.domain.pay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The marks of the chats that nothing else would ask for: a new month, a restore, a first batch. */
class PayEngineCatchUpTest {
    private val january = "2027-01"
    private val secondOfJanuary = PayEpoch.startMillis(january) + 30L * 60 * 60 * 1000
    private val wallet = MemoryWallet()
    private val state = MemoryState()
    private val funds = ScriptedFunds(epoch = january, mailboxes = setOf("mailbox"))
    private val pauses = Pauses()
    private val background = CoroutineScope(Dispatchers.Unconfined)

    private fun engine(now: Long, vararg chats: ActiveChat) = engineOf(
        wallet = wallet,
        state = state,
        funds = funds,
        now = now,
        pauses = pauses,
        chats = { since -> chats.toList().also { assertEquals(PayEpoch.startMillis("2026-12"), since) } },
        background = background,
    )

    private fun named() = funds.frames.map { frame -> frame.map { it.did } }

    @Test
    fun `a session in a new month marks both sides of each active chat, once, though the marks of last month are gone`() = runTest {
        wallet.give(january, 100)
        val engine = engine(secondOfJanuary, ActiveChat("own-1", listOf("peer-1")), ActiveChat("own-2", emptyList()))

        engine.run()
        engine.run()

        assertEquals(listOf(listOf("own-1", "peer-1", "own-2")), named())
        assertEquals(emptyList<Long>(), pauses.taken)
    }

    @Test
    fun `a mark that stands already costs no token and is not asked for again`() = runTest {
        wallet.give(january, 100)
        funds.word = "already"
        val engine = engine(secondOfJanuary, ActiveChat("own", listOf("peer")))

        engine.markChats()
        engine.markChats()

        assertEquals(1, funds.frames.size)
        assertEquals(100, wallet.freshCount(january))
    }

    @Test
    fun `a batch marks the chats some hours after it arrives`() = runTest {
        var now = MID_DECEMBER
        val clock = Pauses(onPause = { now += it })
        val engine = engineOf(wallet = wallet, state = state, crypto = ContractCrypto(batch = 40), funds = ScriptedFunds(), clock = { now }, pauses = clock, chats = { listOf(ActiveChat("own", listOf("peer"))) }, background = background)

        engine.resume()

        assertEquals(setOf("own", "peer"), wallet.fundedMarks.map { it.first }.toSet())
        assertTrue("a purchase and the marks are hours apart", now - MID_DECEMBER in PayEngine.MONTH_CHECK_MS..PayEngine.RENEWAL_SPREAD_MS)
    }

    @Test
    fun `after a batch only an invite made just now is marked at once`() = runTest {
        wallet.give(january, 100)
        state.setNotBefore("marks-held", secondOfJanuary + PayEngine.MONTH_CHECK_MS)
        val engine = engine(secondOfJanuary)
        val old = OpenInvite("old", Long.MAX_VALUE, made = secondOfJanuary - PayEngine.INVITE_SHOWN_MS)

        engine.fundInvites(listOf(old))
        assertTrue(funds.frames.isEmpty())
        engine.fundInvites(listOf(old, OpenInvite("shown", Long.MAX_VALUE, made = secondOfJanuary)))

        assertEquals(listOf(listOf("shown")), named())
    }

    @Test
    fun `tokens are left for new contacts, and the most recent chats go first`() = runTest {
        wallet.give(january, PayEngine.CHAT_RESERVE + 2)

        engine(secondOfJanuary, ActiveChat("new", listOf("new-peer")), ActiveChat("old", listOf("old-peer"))).markChats()

        assertEquals(listOf(listOf("new", "new-peer")), named())
    }

    @Test
    fun `on the first day of a month the marks wait up to ten minutes, drawn once`() = runTest {
        wallet.give(january, 100)

        engine(PayEpoch.startMillis(january) + 1, ActiveChat("own", listOf("peer"))).markChats()

        assertTrue(pauses.taken.single() in 1..PayEngine.CATCH_UP_SPREAD_MS)
        assertEquals(1, state.notBefores.size)
    }

    @Test
    fun `a session open when the month turns marks its chats for the new month within ten minutes, with no reconnect`() = runTest {
        val midnight = PayEpoch.startMillis(january)
        var now = midnight - 90L * 60 * 1000
        var markedAt = 0L
        val open = ScriptedFunds(epoch = "2026-12")
        open.reply = { items ->
            markedAt = now
            FundReply.Results(items.map { "ok" })
        }
        val clock = Pauses(onPause = {
            now += it
            open.epoch = PayEpoch.of(now)
            if (now > midnight + 2 * PayEngine.MONTH_CHECK_MS) throw CancellationException("the session closed")
        })
        wallet.give(january, 100)
        var turns = 0
        val engine = engineOf(wallet = wallet, state = state, funds = open, clock = { now }, pauses = clock, chats = { listOf(ActiveChat("own", listOf("peer"))) }, background = background)

        try {
            engine.followMonths { turns++ }
        } catch (_: CancellationException) {
        }

        assertEquals(listOf(listOf("own", "peer")), open.frames.map { frame -> frame.map { it.did } })
        assertTrue(markedAt - midnight in 1..PayEngine.CATCH_UP_SPREAD_MS)
        assertEquals(1, turns)
    }

    @Test
    fun `more DIDs than one frame holds are spread over the minute`() = runTest {
        wallet.give(january, 200)

        engine(secondOfJanuary, ActiveChat("own", List(70) { "peer-$it" })).markChats()

        assertEquals(listOf(64, 7), funds.frames.map { it.size })
        assertEquals(listOf(PayEngine.FRAME_GAP_MS), pauses.taken)
    }

    @Test
    fun `a mailbox chat is marked on its own link alone, at a time of its own`() = runTest {
        wallet.give(january, 100)
        val engine = engine(secondOfJanuary, ActiveChat("mailbox", listOf("peer")))

        engine.markChats()
        assertTrue(funds.frames.isEmpty())

        engine.renewVia("mailbox")
        assertEquals(listOf(listOf("peer", "mailbox")), named())
        assertEquals(listOf<String?>("mailbox"), funds.vias)
        assertTrue(pauses.taken.single() in 1..PayEngine.MAILBOX_SPREAD_MS)
    }

    @Test
    fun `a mailbox whose link closed before its time is marked at once by the first link after it, in the last week of a month too`() = runTest {
        val december = "2026-12"
        listOf(secondOfJanuary to january, LATE_DECEMBER to december).forEach { (now, epoch) ->
            val wallet = MemoryWallet().apply { give(epoch, 100) }
            val state = MemoryState()
            val funds = ScriptedFunds(epoch = epoch, mailboxes = setOf("mailbox"))
            fun engine(now: Long, pauses: Pauses) = engineOf(wallet = wallet, state = state, funds = funds, now = now, pauses = pauses, chats = { listOf(ActiveChat("mailbox", listOf("peer"))) })

            runCatching { engine(now, Pauses(cutBy = CancellationException("the link closed"))).renewVia("mailbox") }
            assertTrue(funds.frames.isEmpty())
            val later = Pauses()
            engine(PayEpoch.startMillis(PayEpoch.next(epoch)) - 1, later).renewVia("mailbox")

            assertEquals(epoch, listOf(listOf("peer", "mailbox")), funds.frames.map { frame -> frame.map { it.did } })
            assertEquals(epoch, emptyList<Long>(), later.taken)
        }
    }

    @Test
    fun `a mailbox whose time falls in the hold of a batch is marked by the first link after the hold`() = runTest {
        listOf(-1L, 30L * 60 * 1000).forEach { offset ->
            val wallet = MemoryWallet().apply { give(january, 100) }
            val state = MemoryState()
            val funds = ScriptedFunds(epoch = january, mailboxes = setOf("mailbox"))
            var now = secondOfJanuary
            val holdEnd = now + PayEngine.BATCH_HOLD_MIN_MS
            val engine = engineOf(wallet = wallet, state = state, funds = funds, clock = { now }, pauses = Pauses(onPause = { now += it }), chats = { listOf(ActiveChat("mailbox", listOf("peer"))) })
            wallet.setCatchUpAt("mailbox", january, now + offset)
            state.setNotBefore("marks-held", holdEnd)

            engine.renewVia("mailbox")
            assertTrue("$offset", funds.frames.isEmpty())
            now = holdEnd
            engine.renewVia("mailbox")

            assertEquals("$offset", listOf(listOf("peer", "mailbox")), funds.frames.map { frame -> frame.map { it.did } })
        }
    }

    @Test
    fun `after a batch the times of the mailboxes are spread over a day in the first week, then over a week or the rest of the month`() = runTest {
        val hour = 60L * 60 * 1000
        val start = PayEpoch.startMillis(january)
        listOf(
            secondOfJanuary to 24 * hour,
            start + PayEpoch.EARLY_MS + 1 to PayEpoch.EARLY_MS,
            PayEpoch.startMillis("2027-02") - 3 * hour to 2 * hour,
        ).forEach { (now, spread) ->
            val wallet = MemoryWallet().apply { give(january, 100) }
            val state = MemoryState().apply { setNotBefore("marks-held", now + hour) }
            val boxes = List(50) { "mailbox-$it" }
            val engine = engineOf(wallet = wallet, state = state, funds = ScriptedFunds(epoch = january, mailboxes = boxes.toSet()), now = now, chats = { boxes.map { ActiveChat(it, listOf("peer")) } })

            boxes.forEach { engine.renewVia(it) }

            val times = boxes.map { wallet.catchUpAt(it, january)!! - now - hour }
            assertTrue("$spread: $times", times.all { it in 0 until spread } && times.max() > spread / 2)
        }
    }

    @Test
    fun `mailboxes open when the month turns are not marked together, though last month's renewal times have passed`() = runTest {
        wallet.give(january, 100)
        state.mailboxNotBefores["mailbox" to january] = PayEpoch.startMillis(january) - 1

        engine(PayEpoch.startMillis(january) + 1, ActiveChat("mailbox", listOf("peer"))).renewVia("mailbox")

        assertTrue(pauses.taken.single() in 1..PayEngine.MAILBOX_SPREAD_MS)
    }

    @Test
    fun `a phone restored in the last week of a month marks its chats for both months, though the backup carries no marks`() = runTest {
        wallet.give("2026-12", 100)
        wallet.give(january, 100)
        val december = ScriptedFunds(epoch = "2026-12", word = "already")

        engineOf(wallet = wallet, state = state, funds = december, now = LATE_DECEMBER, chats = { listOf(ActiveChat("own-1", emptyList()), ActiveChat("own-group", emptyList())) }).run()

        assertEquals(
            setOf("2026-12", january).flatMap { epoch -> listOf("own-1", "own-group").map { Triple(it, MarkKind.IN, epoch) } }.toSet(),
            wallet.fundedMarks,
        )
        assertEquals("a mark the mediator holds costs nothing", 100, wallet.freshCount("2026-12"))
    }
}
