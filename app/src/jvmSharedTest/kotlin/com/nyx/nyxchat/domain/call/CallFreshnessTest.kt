package com.nyx.nyxchat.domain.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The freshness rules of `docs/protocols/calls.md`, "State machine", the ring-wake deadline and the in-memory
 * helpers [CallManager] applies them with: none reads a wall clock or a sender's clock.
 */
class CallFreshnessTest {

    // age_ms

    @Test
    fun `should hold an offer fresh below 50 000 ms of queue age and stale from there`() {
        assertTrue(CallFreshness.isFresh(0))
        assertTrue(CallFreshness.isFresh(49_999))
        assertFalse(CallFreshness.isFresh(50_000))
        assertFalse(CallFreshness.isFresh(Long.MAX_VALUE))
        assertTrue("a negative age reads as 0", CallFreshness.isFresh(-5))
    }

    @Test
    fun `should ring until receipt plus 50 000 minus age_ms`() {
        assertEquals(1_000_000L + 48_160, CallFreshness.ringDeadline(receiptMs = 1_000_000, ageMs = 1_840))
        assertEquals(1_000_000L + 50_000, CallFreshness.ringDeadline(receiptMs = 1_000_000, ageMs = -20))
    }

    // the ring-wake deadline

    @Test
    fun `should ring 50 s minus the transit the network clock measures`() {
        val deadline = CallFreshness.ringWakeDeadline(receiptMs = 7_000, sentTimeMs = 1_700_000_000_000, networkNowMs = 1_700_000_003_500)

        assertEquals(7_000L + 46_500, deadline)
    }

    @Test
    fun `should clamp the transit to 0 and 40 s so a ring lasts between 10 and 50 s`() {
        val sent = 1_700_000_000_000

        assertEquals("a network clock behind FCM's", 50_000L, CallFreshness.ringWakeDeadline(0, sent, networkNowMs = sent - 60_000))
        assertEquals("a long transit", 10_000L, CallFreshness.ringWakeDeadline(0, sent, networkNowMs = sent + 45_000))
        assertEquals("exactly at the cap", 10_000L, CallFreshness.ringWakeDeadline(0, sent, networkNowMs = sent + 40_000))
    }

    @Test
    fun `should ring 40 s without a network time or, from a transport that names none, a send time`() {
        assertEquals(5_000L + 40_000, CallFreshness.ringWakeDeadline(receiptMs = 5_000, sentTimeMs = 1_700_000_000_000, networkNowMs = null))
        assertEquals(5_000L + 40_000, CallFreshness.ringWakeDeadline(receiptMs = 5_000, sentTimeMs = 0, networkNowMs = 1_700_000_000_000))
    }

    @Test
    fun `should ring the full window on a phone whose own clock runs 60 s fast`() {
        // Given: a 1 s transit; the phone's wall clock reads sentTime + 61 s at receipt
        val sent = 1_700_000_000_000
        val networkNow = sent + 1_000
        val fastDeviceNow = sent + 61_000

        // When: the deadline takes the network clock, and the device clock is no input at all
        val deadline = CallFreshness.ringWakeDeadline(receiptMs = 100, sentTimeMs = sent, networkNowMs = networkNow)

        // Then: 49 s, where measuring the transit on the device clock would have cut the ring to 10 s
        assertEquals(100L + 49_000, deadline)
        assertEquals(100L + 10_000, CallFreshness.ringWakeDeadline(receiptMs = 100, sentTimeMs = sent, networkNowMs = fastDeviceNow))
    }

    // process death

    @Test
    fun `should send a best-effort end only for an interrupted call younger than 2 min`() {
        assertTrue(InterruptedCalls.shouldSendEnd(createdAtWallMs = 1_000_000, nowWallMs = 1_000_000))
        assertTrue(InterruptedCalls.shouldSendEnd(createdAtWallMs = 1_000_000, nowWallMs = 1_119_999))
        assertFalse(InterruptedCalls.shouldSendEnd(createdAtWallMs = 1_000_000, nowWallMs = 1_120_000))
        assertFalse("a row from the future", InterruptedCalls.shouldSendEnd(createdAtWallMs = 1_000_000, nowWallMs = 999_999))
    }

    // the in-memory helpers

    @Test
    fun `should drop a seq seen before and forget the oldest past 256`() {
        val window = SeqWindow()

        assertTrue(window.add(1))
        assertFalse(window.add(1))
        (2L..257L).forEach { assertTrue(window.add(it)) }
        assertTrue("seq 1 left the window", window.add(1))
        assertFalse(window.add(257))
    }

    @Test
    fun `should let three rings from one peer through within 2 min and hold the fourth`() {
        val guard = RingSpamGuard()

        assertTrue(guard.admit("conv-bob", 0))
        assertTrue(guard.admit("conv-bob", 30_000))
        assertTrue(guard.admit("conv-carol", 31_000))
        assertTrue(guard.admit("conv-bob", 60_000))
        assertFalse(guard.admit("conv-bob", 90_000))
        assertTrue("another peer is counted apart", guard.admit("conv-carol", 90_000))
        assertTrue("the window moved past the first two", guard.admit("conv-bob", 150_001))
    }

    @Test
    fun `should read the ice-ufrag of a description`() {
        assertEquals("Xy7q", SdpUfrag.of("v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=ice-ufrag:Xy7q\r\na=ice-pwd:p\r\n"))
        assertEquals("Ab12", SdpUfrag.of("v=0\na=ice-ufrag:Ab12\n"))
        assertNull(SdpUfrag.of("v=0\r\na=ice-pwd:p\r\n"))
        assertNull(SdpUfrag.of("v=0\r\na=ice-ufrag:\r\n"))
    }
}
