package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallSignal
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
        repeat(take().count { it is CallEffect.SendSignal || it is CallEffect.ReleaseIceServers || it is CallEffect.LogCall || it is CallEffect.DropCallLog || it is CallEffect.TellDeclined }) { handle(CallEvent.EffectFinished()) }
    }

    /** A mailbox call the user accepted after the warning: engaged, not yet connected. */
    private suspend fun CallHarness.acceptFrom(peer: CallPeer) {
        check(receive(offer(CallIds.MID_ID), peer))
        check(handle(CallEvent.Accept(CallMedia.AUDIO, warned = true)))
    }

    /** As [acceptFrom], with the answer out, so that a hang-up ends the call and keeps nothing of it. */
    private suspend fun CallHarness.answerFrom(peer: CallPeer) {
        acceptFrom(peer)
        effects.filterIsInstance<CallEffect.CheckPack>().lastOrNull()?.let { check(handle(CallEvent.PackChecked(it.token, packed = true))) }
        check(handle(CallEvent.IceServersGranted(lastGrantToken(), grant())))
        check(handle(CallEvent.LocalDescriptionReady(CallIds.MID_ID, lastOp(), sdp("ours"))))
    }

    @Test
    fun `a push ring holds no link, also after a mailbox call has finished`() = runTest {
        val device = CallHarness(this)
        device.receive(offer(CallIds.MID_ID), from = mailboxBob)
        assertEquals(setOf(mailboxBob.ourDid), device.holds())
        device.handle(CallEvent.Decline)
        device.finishOwedEffects()
        device.advance(CallConstants.OFFER_TTL_MS)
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
        device.answerFrom(mailboxBob)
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
        device.answerFrom(mailboxBob)
        device.handle(CallEvent.HangUp)

        device.handle(CallEvent.StartCall(mailboxCarol, CallMedia.AUDIO, warned = true))
        assertEquals(setOf(mailboxBob.ourDid, mailboxCarol.ourDid), device.holds())

        device.finishOwedEffects()
        assertEquals(setOf(mailboxCarol.ourDid), device.holds())
    }

    @Test
    fun `a declined call keeps its link as long as its caller may still ring`() = runTest {
        class Way(val case: String, val extraMs: Long = 0, val end: suspend CallHarness.() -> Unit = {})
        val ways = listOf(
            Way("missed"),
            Way("declined") { handle(CallEvent.Decline) },
            // The caller of an answered tap may ring for its whole 60 s
            Way("hung up after Answer", CallConstants.CALLER_RING_TIMEOUT_MS - CallConstants.ANSWERABLE_OFFER_AGE_MS) {
                handle(CallEvent.Accept(CallMedia.AUDIO, warned = true))
                handle(CallEvent.HangUp)
            },
        )
        for (way in ways) {
            val device = CallHarness(this)
            val deadline = CallFreshness.ringDeadline(device.now, 0) + way.extraMs
            device.receive(offer(CallIds.MID_ID), from = mailboxBob)
            way.end(device)
            device.finishOwedEffects()

            device.advance(deadline - device.now - 1)
            device.finishOwedEffects()
            assertEquals(way.case, setOf(mailboxBob.ourDid), device.holds())

            device.advance(1)
            device.finishOwedEffects()
            assertEquals(way.case, emptySet<String>(), device.holds())
        }
    }

    @Test
    fun `each declined caller keeps a link of its own until it gives up or the session closes`() = runTest {
        // Given two declined calls
        val device = CallHarness(this)
        for ((id, peer) in listOf(CallIds.MID_ID to mailboxBob, CallIds.OTHER_ID to mailboxCarol)) {
            device.receive(offer(id), from = peer)
            device.handle(CallEvent.Decline)
        }
        device.finishOwedEffects()
        assertEquals(setOf(mailboxBob.ourDid, mailboxCarol.ourDid), device.holds())

        // When one caller gives up, then
        device.receive(CallSignal.End(CallIds.MID_ID, 2, CallEndReason.CANCELLED), from = mailboxBob)
        assertEquals(setOf(mailboxCarol.ourDid), device.holds())

        // When the session closes, then
        device.handle(CallEvent.SessionClosed)
        assertEquals(emptySet<String>(), device.holds())
    }

    @Test
    fun `only so many declined callers are kept, and the oldest goes first`() = runTest {
        val device = CallHarness(this)
        val peers = (1..5).map { CallPeer("conv-$it", "did:peer:2.box-$it", "did:peer:2.them-$it", mailbox = true) }
        for ((index, peer) in peers.withIndex()) {
            device.receive(offer(CallIds.id("2000000$index-0000-4000-8000-000000000001")), from = peer)
            device.handle(CallEvent.Decline)
        }
        device.finishOwedEffects()

        assertEquals(peers.drop(1).mapTo(HashSet()) { it.ourDid }, device.holds())
    }

    @Test
    fun `a lock keeps no declined offer and no link`() = runTest {
        val ways = listOf<Pair<String, suspend CallHarness.() -> Unit>>(
            "locked after the decline" to {
                handle(CallEvent.Decline)
                handle(CallEvent.AppLocked)
            },
            // The ring outlives the lock, and what is declined there leaves nothing
            "declined on the ring a lock left" to {
                environment.closeKeys()
                handle(CallEvent.SessionClosed)
                handle(CallEvent.Decline)
            },
        )
        for ((case, run) in ways) {
            val device = CallHarness(this)
            device.receive(offer(CallIds.MID_ID), from = mailboxBob)
            device.run()
            // What the lock holds back until the keys open
            device.environment.openKeys()
            device.handle(CallEvent.LockStateChanged)
            device.finishOwedEffects()

            assertEquals(case, emptySet<String>(), device.holds())
        }
    }

    @Test
    fun `the holds print no DID`() {
        assertEquals("LinkHolds(…)", LinkHolds(setOf("did:peer:2.x")).toString())
    }
}
