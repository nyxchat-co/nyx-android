package com.nyx.nyxchat.domain.pay

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PayEngineFundTest {
    private val epoch = "2026-12"

    @Test
    fun `an ok spends the token and marks the DID`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 3) }
        val funds = ScriptedFunds()

        val result = engineOf(wallet = wallet, funds = funds).fund(listOf("did:bob"), MarkKind.IN, ownDid = null, group = false)

        assertEquals(setOf("did:bob"), result.funded)
        assertEquals(1, wallet.spentCount(epoch))
        assertTrue(Triple("did:bob", MarkKind.IN, epoch) in wallet.fundedMarks)
        assertEquals(listOf("did:bob"), funds.frames.single().map { it.did })
    }

    private class Case(
        val name: String,
        val words: List<String>,
        val funded: Boolean,
        val spent: Int,
        val reservedAfter: Int,
        val frames: Int,
        val tokens: Int = 3,
        val sentBefore: Boolean = false,
    )

    @Test
    fun `what the mediator says of an item decides whether the DID is marked and what happens to its token`() {
        listOf(
            Case("ok marks the DID and spends the token", listOf("ok"), funded = true, spent = 1, reservedAfter = 0, frames = 1),
            Case("already marks the DID and gives the token back", listOf("already"), funded = true, spent = 0, reservedAfter = 0, frames = 1),
            Case("spent on a token sent for this DID before is our lost answer: marked", listOf("spent"), funded = true, spent = 1, reservedAfter = 0, frames = 1, sentBefore = true),
            Case("spent on a first send went to someone else: asked again with a fresh token", listOf("spent", "ok"), funded = true, spent = 2, reservedAfter = 0, frames = 2),
            Case("spent twice marks nothing", listOf("spent", "spent"), funded = false, spent = 2, reservedAfter = 0, frames = 2),
            Case("spent with no fresh token left is not marked and the DID waits", listOf("spent"), funded = false, spent = 1, reservedAfter = 0, frames = 1, tokens = 1),
            Case("invalid kills the token and marks nothing", listOf("invalid"), funded = false, spent = 1, reservedAfter = 0, frames = 1),
            Case("gone gives the token back and marks nothing", listOf("gone"), funded = false, spent = 0, reservedAfter = 0, frames = 1),
        ).forEach { case ->
            runTest {
                val wallet = MemoryWallet().apply { give(epoch, case.tokens) }
                val funds = ScriptedFunds().apply {
                    var next = 0
                    reply = { items -> FundReply.Results(items.map { case.words[minOf(next++, case.words.size - 1)] }) }
                }
                val engine = engineOf(wallet = wallet, funds = funds)
                if (case.sentBefore) {
                    // The first send's answer is lost: the token stays reserved for the DID
                    val lost = ScriptedFunds().apply { reply = { FundReply.Unavailable } }
                    engineOf(wallet = wallet, funds = lost).fund(listOf("did:bob"), MarkKind.IN, null, false)
                }

                val result = engine.fund(listOf("did:bob"), MarkKind.IN, null, false)

                assertEquals(case.name, case.funded, "did:bob" in result.funded)
                assertEquals(case.name, case.spent, wallet.spentCount(epoch))
                assertEquals(case.name, case.reservedAfter, wallet.reservedFor(epoch).size)
                assertEquals(case.name, case.frames, funds.frames.size)
                assertEquals(case.name, case.funded, Triple("did:bob", MarkKind.IN, epoch) in wallet.fundedMarks)
            }
        }
    }

    @Test
    fun `a token reserved for one DID is never sent for another`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 1) }
        val lost = ScriptedFunds().apply { reply = { FundReply.Unavailable } }
        engineOf(wallet = wallet, funds = lost).fund(listOf("did:bob"), MarkKind.IN, null, false)
        val funds = ScriptedFunds()

        val result = engineOf(wallet = wallet, funds = funds).fund(listOf("did:carol"), MarkKind.IN, null, false)

        assertEquals(setOf("did:carol"), result.noToken)
        assertTrue(funds.frames.isEmpty())
        assertEquals(listOf("did:bob"), wallet.reservedFor(epoch))
    }

    @Test
    fun `a ring is funded as a ring`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 1) }
        val funds = ScriptedFunds()

        engineOf(wallet = wallet, funds = funds).fund(listOf("did:bob"), MarkKind.RING, null, false)

        assertEquals(MarkKind.RING, funds.frames.single().single().kind)
    }

    @Test
    fun `the epoch is the one the session names`() = runTest {
        val wallet = MemoryWallet().apply { give("2027-01", 1) }

        val result = engineOf(wallet = wallet, funds = ScriptedFunds(epoch = "2027-01")).fund(listOf("did:bob"), MarkKind.IN, null, false)

        assertEquals(setOf("did:bob"), result.funded)
    }

    @Test
    fun `with no token the DID is left unfunded and parked`() = runTest {
        val parking = PayParking()
        val funds = ScriptedFunds()

        val result = engineOf(parking = parking, funds = funds).fund(listOf("did:bob"), MarkKind.IN, null, group = false)

        assertEquals(setOf("did:bob"), result.noToken)
        assertTrue(funds.frames.isEmpty())
        assertEquals(setOf("did:bob"), parking.needsSubscription.value)
    }

    @Test
    fun `tokens run out part way down a list and the rest are parked as group members`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 2) }
        val parking = PayParking()

        val result = engineOf(wallet = wallet, parking = parking).fund(listOf("did:a", "did:b", "did:c"), MarkKind.IN, null, group = true)

        assertEquals(setOf("did:a", "did:b"), result.funded)
        assertEquals(setOf("did:c"), result.noToken)
        assertTrue(parking.needsSubscription.value.isEmpty())
    }

    @Test
    fun `our own DID rides on a spare token, and only once`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 5) }
        val funds = ScriptedFunds()
        val engine = engineOf(wallet = wallet, funds = funds)

        engine.fund(listOf("did:bob"), MarkKind.IN, ownDid = "did:me", group = false)
        engine.fund(listOf("did:carol"), MarkKind.IN, ownDid = "did:me", group = false)

        assertEquals(listOf("did:bob", "did:me"), funds.frames[0].map { it.did })
        assertEquals(listOf("did:carol"), funds.frames[1].map { it.did })
    }

    @Test
    fun `our own DID never takes the last token from a peer`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 1) }
        val funds = ScriptedFunds()

        val result = engineOf(wallet = wallet, funds = funds).fund(listOf("did:bob"), MarkKind.IN, ownDid = "did:me", group = false)

        assertEquals(setOf("did:bob"), result.funded)
        assertEquals(listOf("did:bob"), funds.frames.single().map { it.did })
    }

    @Test
    fun `a mediator that does not answer leaves the tokens and the DIDs unfunded`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 2) }
        val funds = ScriptedFunds().apply { reply = { FundReply.Unavailable } }

        val result = engineOf(wallet = wallet, funds = funds).fund(listOf("did:bob"), MarkKind.IN, ownDid = "did:me", group = false)

        assertEquals(setOf("did:bob"), result.failed)
        assertEquals(0, wallet.spentCount(epoch))
    }

    @Test
    fun `more DIDs than a frame holds go in several frames`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 70) }
        val funds = ScriptedFunds()

        val result = engineOf(wallet = wallet, funds = funds).fund((1..70).map { "did:$it" }, MarkKind.IN, null, group = true)

        assertEquals(listOf(64, 6), funds.frames.map { it.size })
        assertEquals(70, result.funded.size)
    }

    @Test
    fun `an open invite costs one token a month, and its mark renews only once it is a chat`() = runTest {
        val next = "2027-01"
        val newYear = PayEpoch.startMillis(next)
        val wallet = MemoryWallet().apply {
            give(epoch, 10)
            give(next, 10)
        }
        val engine = engineOf(wallet = wallet, now = LATE_DECEMBER, chats = { listOf(ActiveChat("did:qr", emptyList())) })
        val invites = listOf(OpenInvite("did:qr", until = newYear - 1), OpenInvite("did:code", until = newYear))

        engine.fundInvites(invites)
        engine.fundInvites(invites)

        assertEquals(2 to 1, wallet.spentCount(epoch) to wallet.spentCount(next))
        engine.run()
        assertEquals(1, wallet.spentCount(next))

        engine.keepInviteMark("did:qr")
        engine.run()
        assertTrue(wallet.isFunded("did:qr", MarkKind.IN, next))
    }

    @Test
    fun `invites leave the last quarter of the tokens to the chats, the newest invite first`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 8) }

        engineOf(wallet = wallet).fundInvites((1..9).map { OpenInvite("did:$it", Long.MAX_VALUE) })

        assertEquals((4..9).map { "did:$it" }.toSet(), wallet.fundedMarks.map { it.first }.toSet())
    }

    @Test
    fun `the open invites are marked when a connection opens and again when a batch arrives`() = runTest {
        val wallet = MemoryWallet()
        val held = mutableListOf<Int>()

        engineOf(wallet = wallet, markInvites = { held += wallet.freshCount(epoch) }).run()

        assertEquals(listOf(0, 4), held)
    }
}
