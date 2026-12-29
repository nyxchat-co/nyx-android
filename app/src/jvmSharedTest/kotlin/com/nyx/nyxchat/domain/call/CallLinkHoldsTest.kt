package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.LinkHolds
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which mailbox links the call state asks to hold: the current call, a waiting ring and a call still sending its `end`, never a main-account call. */
class CallLinkHoldsTest {

    private val mailboxBob = BOB.copy(ourDid = "did:peer:2.box-bob", mailbox = true)
    private val mailboxCarol = CAROL.copy(ourDid = "did:peer:2.box-carol", mailbox = true)

    private fun CallHarness.holds(): Set<String> = state.linkHolds.dids

    private suspend fun CallHarness.finishOwedEffects() {
        repeat(take().count { it is CallEffect.SendSignal || it is CallEffect.ReleaseIceServers || it is CallEffect.LogCall || it is CallEffect.DropCallLog }) { handle(CallEvent.EffectFinished()) }
    }

    /** A mailbox call the user accepted after the warning: engaged, not yet connected. */
    private suspend fun CallHarness.acceptFrom(peer: CallPeer) {
        check(receive(offer(CallIds.MID_ID), peer))
        check(handle(CallEvent.Accept(CallMedia.AUDIO, warned = true)))
    }

    @Test
    fun `a push ring holds no link, also after a mailbox call has finished`() = runTest {
        val device = CallHarness(this)
        device.receive(offer(CallIds.MID_ID), from = mailboxBob)
        assertEquals(setOf(mailboxBob.ourDid), device.holds())
        device.handle(CallEvent.Decline)
        device.finishOwedEffects()
        assertEquals(emptySet<String>(), device.holds())

        device.environment.closeKeys()
        device.environment.keyguardLocked = true
        device.environment.inForeground = false
        device.handle(CallEvent.RingWake(sentTimeMs = 1_700_000_000_000, networkNowMs = 1_700_000_001_000, ringId = 1L))

        assertEquals(emptySet<String>(), device.holds())
    }

    @Test
    fun `a call that rings on a main-account chat holds no link`() = runTest {
        val device = CallHarness(this)
        device.receive(offer(CallIds.MID_ID), from = BOB)
        assertEquals(emptySet<String>(), device.holds())
    }

    @Test
    fun `a promoted waiting ring holds its own link and the old call's once its end is out`() = runTest {
        val device = CallHarness(this)
        device.acceptFrom(mailboxBob)
        device.receive(offer(CallIds.OTHER_ID), from = mailboxCarol)
        assertEquals("the waiting ring is held as soon as it waits", setOf(mailboxBob.ourDid, mailboxCarol.ourDid), device.holds())

        device.handle(CallEvent.EndAndAnswerWaiting(CallIds.OTHER_ID, warned = true))
        assertEquals("the end of the old call still goes out on its link", setOf(mailboxBob.ourDid, mailboxCarol.ourDid), device.holds())

        device.finishOwedEffects()
        assertEquals(setOf(mailboxCarol.ourDid), device.holds())
    }

    @Test
    fun `a call started while the last one is finishing holds its own link`() = runTest {
        val device = CallHarness(this)
        device.acceptFrom(mailboxBob)
        device.handle(CallEvent.HangUp)

        device.handle(CallEvent.StartCall(mailboxCarol, CallMedia.AUDIO, warned = true))
        assertEquals(setOf(mailboxBob.ourDid, mailboxCarol.ourDid), device.holds())

        device.finishOwedEffects()
        assertEquals(setOf(mailboxCarol.ourDid), device.holds())
    }

    @Test
    fun `the holds print no DID`() {
        assertEquals("LinkHolds(…)", LinkHolds(setOf("did:peer:2.x")).toString())
    }
}
