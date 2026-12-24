package com.nyx.nyxchat.domain.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The mediator's received time and the clamp that turns it into a message's timestamp. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class InboundReceivedAtTest {

    @Test
    fun `an integer in range is a time`() {
        assertEquals(1_700_000_000_000L, InboundReceivedAt.parse(1_700_000_000_000L))
        // An Int is at most 2^31 milliseconds, which is January 1970: before the app existed
        assertNull(InboundReceivedAt.parse(2_000_000_000))
    }

    @Test
    fun `anything else is no time`() {
        listOf<Any?>(null, "1700000000000", 1.7e12, 0L, -1L, 1_000L, 5_000_000_000_000L, true).forEach {
            assertNull("$it", InboundReceivedAt.parse(it))
        }
    }

    @Test
    fun `a time ahead of now is held to now, and none at all is now`() {
        val now = 1_700_000_100_000L

        assertEquals(1_700_000_000_000L, InboundReceivedAt.timestampOf(doc(1_700_000_000_000L), now))
        assertEquals(now, InboundReceivedAt.timestampOf(doc(1_700_000_900_000L), now))
        assertEquals(now, InboundReceivedAt.timestampOf(JSONObject(), now))
        assertEquals(now, InboundReceivedAt.timestampOf(JSONObject().put("received_at", "soon"), now))
    }

    @Test
    fun `a resend of history is stamped with the time it was written, never later than the mediator's time`() {
        val now = 1_700_000_100_000L
        val received = 1_700_000_000_000L

        assertEquals(1_699_999_000_000L, InboundReceivedAt.timestampOf(doc(received, sentAt = 1_699_999_000_000L), now))
        // A time ahead of the mediator's is held to it, so a peer cannot put a message in the future
        assertEquals(received, InboundReceivedAt.timestampOf(doc(received, sentAt = received + 5_000L), now))
        // With no mediator time, the time of now does the same
        assertEquals(1_699_999_000_000L, InboundReceivedAt.timestampOf(JSONObject().put("sent_at", 1_699_999_000_000L), now))
    }

    @Test
    fun `a time the sender names is held to the window a resend reaches, and one that is no time is ignored`() {
        val now = 1_700_000_100_000L
        val received = 1_700_000_000_000L
        val window = com.nyx.nyxchat.constants.AppConstants.Ratchet.RESEND_MAX_AGE_MS

        assertEquals(received - window, InboundReceivedAt.timestampOf(doc(received, sentAt = 1_600_000_000_000L), now))
        listOf<Any?>("yesterday", 1.69e12, 0L, -1L, 5_000_000_000_000L, true).forEach {
            assertEquals("$it", received, InboundReceivedAt.timestampOf(JSONObject().put("received_at", received).put("sent_at", it), now))
        }
    }

    private val minute = 60_000L

    @Test
    fun `an auto reply a second after the open sorts after it when the device runs two minutes ahead`() {
        // The mediator took the open at t0; this device's clock is 2 minutes ahead and the frame took 50 ms
        val t0 = 1_700_000_000_000L
        val ahead = 2 * minute
        val offset = com.nyx.nyxchat.data.websocket.MediatorClockOffset()
        offset.seed(serverTime = t0, now = t0 + ahead + 80L)

        val openArrives = t0 + ahead + 50L
        val openStamp = offset.adjust(t0, openArrives)
        val replyArrives = t0 + 1_000L + ahead + 50L
        val replyStamp = offset.adjust(t0 + 1_000L, replyArrives)

        assertEquals(openArrives, openStamp)
        assertEquals(openStamp + 1_000L, replyStamp)
    }

    @Test
    fun `a queue of old frames keeps its sent times when the upgrade reply seeded the offset`() {
        val offset = com.nyx.nyxchat.data.websocket.MediatorClockOffset()
        val now = 1_700_000_000_000L
        val hourAgo = now - 3_600_000L

        offset.seed(serverTime = now - 2_000L, now = now) // the device runs 2 s ahead
        // Both frames waited an hour in the mediator's queue
        assertEquals(hourAgo + 2_000L, offset.adjust(hourAgo, now))
        assertEquals(hourAgo + 60_000L + 2_000L, offset.adjust(hourAgo + 60_000L, now))
    }

    @Test
    fun `a queued frame read before the new connection's Date keeps its own time and makes no offset`() {
        val offset = com.nyx.nyxchat.data.websocket.MediatorClockOffset()
        val now = 1_700_000_000_000L
        offset.seed(now, now)
        offset.reset()

        assertEquals(now - 3_600_000L, offset.adjust(now - 3_600_000L, now))
        assertEquals(now - 1_800_000L, offset.adjust(now - 1_800_000L, now))
        assertEquals(now, offset.adjust(now + 5_000L, now))
    }

    @Test
    fun `a delayed frame does not lift the offset, and a new connection starts afresh`() {
        val offset = com.nyx.nyxchat.data.websocket.MediatorClockOffset()
        val sent = 1_700_000_000_000L

        offset.seed(sent, sent + 100L)
        // A frame that sat in the queue for an hour is stamped with when it was sent
        assertEquals(sent - 3_600_000L + 100L, offset.adjust(sent - 3_600_000L, sent + 100L))
        // Reset: the next connection's clock offset is learned again
        offset.reset()
        offset.seed(sent, sent + 5L)
        assertEquals(sent + 5L, offset.adjust(sent, sent + 5L))
    }

    @Test
    fun `an offset never puts a stamp later than now`() {
        val offset = com.nyx.nyxchat.data.websocket.MediatorClockOffset()
        val sent = 1_700_000_000_000L

        offset.seed(sent, sent + 10L)
        // The mediator's time runs ahead of anything seen: the stamp is held at now
        assertEquals(sent + 500L, offset.adjust(sent + 900L, sent + 500L))
    }

    private fun doc(receivedAt: Long, sentAt: Long): JSONObject = JSONObject().put("received_at", receivedAt).put("sent_at", sentAt)

    private fun doc(receivedAt: Long) = JSONObject().put("received_at", receivedAt)
}
