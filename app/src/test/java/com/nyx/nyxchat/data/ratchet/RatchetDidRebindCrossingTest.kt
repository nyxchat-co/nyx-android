package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.TestNyxChatApplication
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The crossing window of a `did-rebind` (`docs/protocols/mailboxes.md`): after the contact applied the
 * rebind, what we still sent from the old DID `O` is dropped by it. Once our session to the new DID `N`
 * exists, the ratchet's owed resend sends again what has no delivery, from `N`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class RatchetDidRebindCrossingTest {

    private val networks = RatchetNetworks()

    @After
    fun tearDown() = networks.close()

    private fun TestScope.network() = networks.open(this)

    @Test
    fun `a message sent from the old DID after the contact moved is sent again from the new one`() = runTest {
        val net = network()
        val alice = net.peer("alice", ALICE, NEW)
        val bob = net.peer("bob", BOB)
        val chatA = alice.seedDirect(ALICE, BOB)
        val chatB = bob.seedDirect(BOB, ALICE)
        alice.service.startOutbound(ALICE, BOB, bob.service.mintBundle(BOB))
        alice.connect()
        alice.send(chatA, ALICE, "before")
        net.settle()
        bob.connect()
        net.settle()
        assertEquals(listOf("before"), bob.textsFrom(chatB, ALICE))

        // Bob applies the rebind: his pair with ALICE becomes a fresh session to NEW, with a first frame and a resend owed
        bob.service.rebindPeer(BOB, ALICE, NEW, alice.service.mintBundle(NEW))
        bob.disconnect()
        // Alice has not heard of it and writes from the old DID
        alice.send(chatA, ALICE, "crossing")
        net.settle()

        // Bob's first frame reaches NEW, and Alice's chat moves to it
        bob.connect()
        net.settle()
        assertEquals(1, alice.sessionCount(NEW, BOB))
        alice.database.messageDao().reassignWireSender(chatA, ALICE, NEW)
        alice.service.oweResend(NEW, BOB)
        assertTrue(alice.service.owedOf(NEW, BOB)?.resend == true)
        alice.connect()
        net.settle()

        assertTrue("the resend ran from the new DID", alice.service.owedOf(NEW, BOB)?.resend != true)
    }

    private companion object {
        const val NEW = "did:peer:2.EzAliceMailbox"
    }
}
