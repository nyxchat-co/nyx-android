package com.nyx.nyxchat.domain.pay

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PayEngineMailboxRenewalTest {
    private val wallet = MemoryWallet()
    private val state = MemoryState()
    private val funds = ScriptedFunds(mailboxes = setOf(MAILBOX))

    private val chats = ActiveChats { listOf(ActiveChat(MAILBOX, listOf(PEER_OF_MAILBOX_CHAT))) }

    private suspend fun fundedInDecember() {
        wallet.give("2026-12", 6)
        engineOf(wallet = wallet, state = state, funds = funds).fund(listOf(PEER_OF_MAILBOX_CHAT), MarkKind.RING, MAILBOX, group = false)
        funds.frames.clear()
        funds.vias.clear()
        wallet.give("2027-01", 6)
    }

    @Test
    fun `the renewal of a mailbox chat goes on that mailbox's link and the main socket never names its dids`() = runTest {
        fundedInDecember()
        val late = engineOf(wallet = wallet, state = state, funds = funds, now = LATE_DECEMBER, chats = chats)
        late.run()
        assertTrue(funds.frames.flatten().none { it.did == PEER_OF_MAILBOX_CHAT || it.did == MAILBOX })

        state.mailboxNotBefores[MAILBOX to "2027-01"] = 0L
        late.renewVia(MAILBOX)

        val onMailbox = funds.frames.zip(funds.vias).filter { (_, via) -> via == MAILBOX }.flatMap { it.first }
        assertEquals(setOf(PEER_OF_MAILBOX_CHAT, MAILBOX), onMailbox.map { it.did }.toSet())
        assertTrue(funds.vias.all { it == MAILBOX })
    }

    @Test
    fun `a mailbox renewal waits for its due time and draws it inside the week before the epoch`() = runTest {
        fundedInDecember()
        val late = engineOf(wallet = wallet, state = state, funds = funds, now = LATE_DECEMBER, chats = chats)

        late.renewVia(MAILBOX)

        val due = state.mailboxNotBefores.getValue(MAILBOX to "2027-01")
        assertTrue("the due time is never a preferences key", state.notBefores.keys.none { it.startsWith("fund-2027-01-") })
        assertTrue(due >= PayEpoch.startMillis("2027-01") - PayEpoch.EARLY_MS)
        assertTrue(due < PayEpoch.startMillis("2027-01"))
        assertEquals(due <= LATE_DECEMBER, funds.frames.isNotEmpty())
        assertFalse(funds.vias.any { it != MAILBOX })
    }

    private companion object {
        const val MAILBOX = "did:peer:2.Ez6LSmailbox"
        const val PEER_OF_MAILBOX_CHAT = "did:peer:2.Ez6LSpeer"
    }
}
