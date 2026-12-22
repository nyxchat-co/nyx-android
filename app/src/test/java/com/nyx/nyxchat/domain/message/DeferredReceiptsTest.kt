package com.nyx.nyxchat.domain.message

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for [DeferredReceipts], the in-memory holder for `delivered` receipts that reach this
 * device before the whistle accept binding their sender DID (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * The bounds are the part worth pinning: any DID that knows ours can send receipts, so the holder
 * keeps at most 32 sender DIDs (the least recently deferred goes first) and 256 distinct ids per
 * DID (the earliest stay).
 */
class DeferredReceiptsTest {

    private val deferredReceipts = DeferredReceipts()

    @Test
    fun `should return the held ids when they are taken for the same DID`() {
        // Given
        deferredReceipts.defer(THREAD_DID, listOf(MESSAGE_ID, OTHER_MESSAGE_ID))

        // When
        val taken = deferredReceipts.take(THREAD_DID)

        // Then in the order they were held
        assertEquals(listOf(MESSAGE_ID, OTHER_MESSAGE_ID), taken)
    }

    @Test
    fun `should hold ids for each DID apart when several DIDs defer`() {
        // Given
        deferredReceipts.defer(THREAD_DID, listOf(MESSAGE_ID))
        deferredReceipts.defer(OTHER_DID, listOf(OTHER_MESSAGE_ID))

        // When / Then
        assertEquals(listOf(OTHER_MESSAGE_ID), deferredReceipts.take(OTHER_DID))
        assertEquals(listOf(MESSAGE_ID), deferredReceipts.take(THREAD_DID))
    }

    @Test
    fun `should hold nothing more for a DID when its ids have been taken`() {
        // Given
        deferredReceipts.defer(THREAD_DID, listOf(MESSAGE_ID))
        deferredReceipts.take(THREAD_DID)

        // When
        val second = deferredReceipts.take(THREAD_DID)

        // Then a replay happens once
        assertEquals(emptyList<String>(), second)
        assertEquals(0, deferredReceipts.size)
    }

    @Test
    fun `should return an empty list when nothing is held for the DID`() {
        // Given
        deferredReceipts.defer(THREAD_DID, listOf(MESSAGE_ID))

        // When / Then
        assertEquals(emptyList<String>(), deferredReceipts.take(OTHER_DID))
        assertEquals(1, deferredReceipts.size)
    }

    @Test
    fun `should merge and de-duplicate ids when one DID defers repeatedly`() {
        // Given a receipt redelivered, then a second one for a later message
        deferredReceipts.defer(THREAD_DID, listOf(MESSAGE_ID, MESSAGE_ID))
        deferredReceipts.defer(THREAD_DID, listOf(MESSAGE_ID, OTHER_MESSAGE_ID))

        // When
        val taken = deferredReceipts.take(THREAD_DID)

        // Then each id once, first-held first
        assertEquals(listOf(MESSAGE_ID, OTHER_MESSAGE_ID), taken)
        assertEquals(0, deferredReceipts.size)
    }

    @Test
    fun `should keep the first 256 distinct ids when one DID defers more`() {
        // Given 300 distinct ids over two receipts
        deferredReceipts.defer(THREAD_DID, (0 until 200).map { "id-$it" })
        deferredReceipts.defer(THREAD_DID, (200 until 300).map { "id-$it" })

        // When
        val taken = deferredReceipts.take(THREAD_DID)

        // Then the earliest 256 stay, as the handler keeps the first ids of an oversized receipt
        assertEquals((0 until 256).map { "id-$it" }, taken)
    }

    @Test
    fun `should spend none of the id cap on repeats when the cap is near`() {
        // Given 255 ids, then a receipt repeating one of them before a new one
        deferredReceipts.defer(THREAD_DID, (0 until 255).map { "id-$it" })
        deferredReceipts.defer(THREAD_DID, listOf("id-0", "id-255", "id-256"))

        // When
        val taken = deferredReceipts.take(THREAD_DID)

        // Then the repeat is folded in and the 256th distinct id is the one that fits
        assertEquals((0 until 256).map { "id-$it" }, taken)
    }

    @Test
    fun `should hold only ids inside section 2 when a caller passes others`() {
        // Given
        deferredReceipts.defer(THREAD_DID, listOf("", "has space", "a".repeat(129), MESSAGE_ID))

        // When / Then
        assertEquals(listOf(MESSAGE_ID), deferredReceipts.take(THREAD_DID))
    }

    @Test
    fun `should hold nothing when no id is usable or the DID is blank`() {
        // When
        deferredReceipts.defer(THREAD_DID, emptyList())
        deferredReceipts.defer(THREAD_DID, listOf("has space"))
        deferredReceipts.defer(" ", listOf(MESSAGE_ID))

        // Then
        assertEquals(0, deferredReceipts.size)
    }

    @Test
    fun `should evict the least recently deferred DID when a 33rd DID defers`() {
        // Given 32 DIDs, the first of them deferred again last
        (0 until 32).forEach { deferredReceipts.defer(did(it), listOf(MESSAGE_ID)) }
        deferredReceipts.defer(did(0), listOf(OTHER_MESSAGE_ID))

        // When a 33rd DID defers
        deferredReceipts.defer(did(32), listOf(MESSAGE_ID))

        // Then DID 1, now the least recently deferred, is the one that went
        assertEquals(32, deferredReceipts.size)
        assertEquals(emptyList<String>(), deferredReceipts.take(did(1)))
        assertEquals(listOf(MESSAGE_ID, OTHER_MESSAGE_ID), deferredReceipts.take(did(0)))
        assertEquals(listOf(MESSAGE_ID), deferredReceipts.take(did(32)))
    }

    @Test
    fun `should count sender DIDs when size is read`() {
        // Given
        assertEquals(0, deferredReceipts.size)

        // When
        deferredReceipts.defer(THREAD_DID, listOf(MESSAGE_ID, OTHER_MESSAGE_ID))
        deferredReceipts.defer(OTHER_DID, listOf(MESSAGE_ID))

        // Then two DIDs, whatever the ids per DID
        assertEquals(2, deferredReceipts.size)
    }

    private fun did(index: Int) = "did:peer:2.Ez6LSthread$index"

    private companion object {
        const val THREAD_DID = "did:peer:2.Ez6LSthread"
        const val OTHER_DID = "did:peer:2.Ez6LSother"

        const val MESSAGE_ID = "message-uuid-1"
        const val OTHER_MESSAGE_ID = "message-uuid-2"
    }

    @Test
    fun `should hold nothing when the sender DID is longer than the cap`() {
        val holder = DeferredReceipts()
        val oversized = "did:peer:2." + "E".repeat(2_100)

        holder.defer(oversized, listOf("11111111-1111-4111-8111-111111111111"))

        assertEquals(0, holder.size)
        assertEquals(emptyList<String>(), holder.take(oversized))
    }
}
