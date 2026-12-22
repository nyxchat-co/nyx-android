package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.constants.AppConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * Unit tests for [UnpackAttempts] — the per-frame count behind the cap on transient unpack
 * failures.
 *
 * The count has to follow the frame, not the delivery: the mediator mints a new `delivery_id` for
 * every delivery of one stored message, so [WebSocketManager] records the frame's
 * [MediatorEnvelope.Inbound.redeliveryKey], which is the same on every delivery. The class keeps a
 * digest of that key and never the text itself.
 *
 * Robolectric supplies the real `org.json` for the test that derives its keys through
 * [MediatorEnvelope.parse]; with `isReturnDefaultValues = true` the plain-JVM stubs would parse
 * nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class UnpackAttemptsTest {

    private companion object {
        const val FRAME = "{\"protected\":\"eyJhbGciOiJFQ0RILUVTIn0\",\"ciphertext\":\"frame-one\"}"
        const val OTHER_FRAME = "{\"protected\":\"eyJhbGciOiJFQ0RILUVTIn0\",\"ciphertext\":\"frame-two\"}"
    }

    @Test
    fun `should count one when a frame fails for the first time`() {
        val attempts = UnpackAttempts()

        assertEquals(1, attempts.record(FRAME))
    }

    @Test
    fun `should count up when the same frame fails again`() {
        val attempts = UnpackAttempts()

        val counts = List(4) { attempts.record(FRAME) }

        assertEquals(listOf(1, 2, 3, 4), counts)
    }

    @Test
    fun `should count each frame on its own when distinct frames fail`() {
        val attempts = UnpackAttempts()

        attempts.record(FRAME)
        attempts.record(FRAME)

        assertEquals(1, attempts.record(OTHER_FRAME))
        assertEquals(3, attempts.record(FRAME))
        assertEquals(2, attempts.record(OTHER_FRAME))
    }

    @Test
    fun `should add to one count when every delivery of one stored message fails`() {
        // Given - both shapes the mediator delivers a stored message in, each delivery under its
        // own delivery id: a wrapper beside the stored object, and the object carrying the id itself
        val shapes = listOf<(String) -> String>(
            { deliveryId -> "{\"json\":$FRAME,\"delivery_id\":\"$deliveryId\"}" },
            { deliveryId -> FRAME.dropLast(1) + ",\"delivery_id\":\"$deliveryId\"}" },
        )

        for (shape in shapes) {
            val attempts = UnpackAttempts()
            val deliveries = listOf("delivery-1", "delivery-2", "delivery-3").map(shape)

            // When - each delivery is recorded under the key MediatorEnvelope derives from it
            val counts = deliveries.map { frame -> attempts.record(MediatorEnvelope.parse(frame).redeliveryKey) }

            // Then - three deliveries, one frame, and the count reached 3
            assertEquals(listOf(1, 2, 3), counts)
            assertEquals(1, attempts.size)
        }
    }

    @Test
    fun `should count frames rather than failures when size is read`() {
        val attempts = UnpackAttempts()
        assertEquals(0, attempts.size)

        repeat(3) { attempts.record(FRAME) }
        attempts.record(OTHER_FRAME)

        assertEquals(2, attempts.size)
    }

    @Test
    fun `should evict the frame recorded least recently when a full map takes a new frame`() {
        // Given - the map filled to its bound, the oldest entry first
        val capacity = AppConstants.WebSocket.UNPACK_ATTEMPTS_CAPACITY
        val attempts = UnpackAttempts()
        attempts.record("oldest")
        attempts.record("frequent")
        repeat(capacity - 2) { index -> attempts.record("filler-$index") }
        assertEquals(capacity, attempts.size)

        // When - the frequent frame fails again, then a new frame arrives
        assertEquals(2, attempts.record("frequent"))
        assertEquals(1, attempts.record("newcomer"))

        // Then - the map stayed at its bound, the frequent frame kept its count
        assertEquals(capacity, attempts.size)
        assertEquals(3, attempts.record("frequent"))

        // And - the least recently recorded frame made room, so it starts over
        assertEquals(1, attempts.record("oldest"))
        assertEquals(capacity, attempts.size)
    }

    @Test
    fun `should evict in the order frames were last recorded when the bound is smaller`() {
        // Given
        val attempts = UnpackAttempts(capacity = 2)
        attempts.record("a")
        attempts.record("b")
        attempts.record("a")

        // When - a third frame arrives, "b" is the one recorded least recently
        attempts.record("c")

        // Then
        assertEquals(2, attempts.size)
        assertEquals(3, attempts.record("a"))
        assertEquals(1, attempts.record("b"))
    }

    @Test
    fun `should keep only a digest when a frame is recorded`() {
        // Given
        val attempts = UnpackAttempts()
        attempts.record(FRAME)

        // When - every value the instance holds, reached through its fields
        val stored = storedStrings(attempts)

        // Then - the frame text is nowhere, and one frame is counted
        assertFalse(stored.any { it.contains("frame-one") })
        assertTrue(stored.any { it.length == 64 && it.all { c -> c in "0123456789abcdef" } })
        assertEquals(1, attempts.size)
    }

    @Test
    fun `should count every failure when one frame fails on many threads at once`() {
        // Given
        val attempts = UnpackAttempts()
        val threads = 8
        val perThread = 500
        val start = CountDownLatch(1)

        // When
        val workers = List(threads) {
            thread {
                start.await()
                repeat(perThread) { attempts.record(FRAME) }
            }
        }
        start.countDown()
        workers.forEach { it.join() }

        // Then
        assertEquals(threads * perThread + 1, attempts.record(FRAME))
    }

    /** Every string reachable from the instance's own fields, map keys and values included. */
    private fun storedStrings(attempts: UnpackAttempts): List<String> = UnpackAttempts::class.java.declaredFields.flatMap { field ->
        field.isAccessible = true
        when (val value = field.get(attempts)) {
            null -> emptyList()
            is Map<*, *> -> value.keys.map { it.toString() } + value.values.map { it.toString() }
            is Collection<*> -> value.map { it.toString() }
            is CharArray -> listOf(String(value))
            else -> listOf(value.toString())
        }
    }
}
