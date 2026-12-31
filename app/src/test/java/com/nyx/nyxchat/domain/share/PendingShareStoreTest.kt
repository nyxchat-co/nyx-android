package com.nyx.nyxchat.domain.share

import com.nyx.nyxchat.domain.share.model.SharedContent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingShareStoreTest {

    private var now = 0L
    private val store = PendingShareStore { now }
    private val content = SharedContent(media = listOf("content://media/1"), text = "hi")

    private fun awaiting() = runBlocking { store.awaitingTarget.first() }

    @Test
    fun `should hold an offered share until a conversation is picked`() {
        assertNull(awaiting())

        store.offer(content)

        assertEquals(content, awaiting())
    }

    @Test
    fun `should hand the share to the chosen conversation once`() {
        store.offer(content)

        assertTrue(store.chooseTarget(content, "c1"))

        assertNull("no longer awaiting a target", awaiting())
        assertNull("another chat gets nothing", store.claim("c2"))
        assertEquals(content, store.claim("c1"))
        assertNull("the claim empties the store", store.claim("c1"))
    }

    @Test
    fun `should not hand a share to a chat before one was chosen`() {
        store.offer(content)

        assertNull(store.claim("c1"))
        assertEquals(content, awaiting())
    }

    @Test
    fun `should drop the share when the user backs out`() {
        store.offer(content)

        store.cancel()

        assertNull(awaiting())
        assertFalse(store.chooseTarget(content, "c1"))
    }

    @Test
    fun `should replace a waiting share with a newer one`() {
        val newer = SharedContent(text = "newer")
        store.offer(content)

        store.offer(newer)
        assertFalse("the pick was made for the share that is gone", store.chooseTarget(content, "c1"))
        assertEquals("which changes nothing", newer, awaiting())
        store.chooseTarget(newer, "c1")

        assertEquals(newer, store.claim("c1"))
    }

    @Test
    fun `should refuse a second pick of the same share`() {
        store.offer(content)
        store.chooseTarget(content, "c1")

        assertFalse(store.chooseTarget(content, "c2"))
    }

    @Test
    fun `should forget a pick whose chat never claimed it`() {
        store.offer(content)
        store.chooseTarget(content, "c1")

        now += 60_000_000_000L

        assertNull(store.claim("c1"))
        assertNull(store.claim("c1"))
    }

    @Test
    fun `should drop a share nobody placed for ten minutes at the next pick`() {
        store.offer(content)

        now += 601_000_000_000L

        assertFalse(store.chooseTarget(content, "c1"))
        assertNull(awaiting())
    }

    @Test
    fun `should still place a share within ten minutes`() {
        store.offer(content)

        now += 500_000_000_000L

        assertTrue(store.chooseTarget(content, "c1"))
        assertEquals(content, store.claim("c1"))
    }

    @Test
    fun `should replace an expired chosen target with a new offer`() {
        store.offer(content)
        store.chooseTarget(content, "c1")
        now += 60_000_000_000L
        val newer = SharedContent(text = "newer")

        store.offer(newer)

        assertEquals(newer, awaiting())
        assertNull(store.claim("c1"))
    }

    @Test
    fun `should give the share to a send once, and not one that was replaced meanwhile`() {
        store.offer(content)
        store.offer(SharedContent(text = "newer"))
        assertFalse("the picker showed the older one", store.take(content))

        store.offer(content)

        assertTrue(store.take(content))
        assertFalse(store.take(content))
        assertNull(awaiting())
    }

    @Test
    fun `should hand a chat the text as edited on the picker`() {
        listOf("changed" to "changed", "" to null).forEach { (typed, expected) ->
            store.offer(content)

            store.chooseTarget(content, "c1", typed)

            assertEquals(content.copy(text = expected), store.claim("c1"))
        }
    }
}
