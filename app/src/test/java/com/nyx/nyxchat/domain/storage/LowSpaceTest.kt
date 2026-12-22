package com.nyx.nyxchat.domain.storage

import com.nyx.nyxchat.domain.storage.usecase.DismissLowSpaceBannerUseCase
import com.nyx.nyxchat.domain.storage.usecase.GetLowSpaceBannerUseCase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class LowSpaceTest {
    private val gib = 1L shl 30

    @Test
    fun `a big phone is low under 1 GiB, not under 10 percent`() {
        val total = 256 * gib
        assertTrue(LowSpacePolicy.isLow(freeBytes = gib - 1, totalBytes = total))
        assertFalse(LowSpacePolicy.isLow(freeBytes = gib, totalBytes = total))
        // 10% of 256 GiB is 25.6 GiB, and 20 GiB free is still enough: the smaller threshold wins
        assertFalse(LowSpacePolicy.isLow(freeBytes = 20 * gib, totalBytes = total))
    }

    @Test
    fun `a small phone is low under 10 percent, not under 1 GiB`() {
        val total = 8 * gib
        // 10% of 8 GiB is 0.8 GiB, the smaller threshold
        assertTrue(LowSpacePolicy.isLow(freeBytes = total / 10 - 1, totalBytes = total))
        assertFalse(LowSpacePolicy.isLow(freeBytes = total / 10, totalBytes = total))
        assertFalse(LowSpacePolicy.isLow(freeBytes = (0.9 * gib).toLong(), totalBytes = total))
    }

    @Test
    fun `an unreadable total never raises the banner`() {
        assertFalse(LowSpacePolicy.isLow(freeBytes = 0, totalBytes = 0))
    }

    @Test
    fun `a dismissal lasts 7 days`() {
        val dismissedAt = 1_000L
        val sevenDays = TimeUnit.DAYS.toMillis(7)
        assertTrue(LowSpacePolicy.isDismissed(dismissedAt, now = dismissedAt + sevenDays - 1))
        assertFalse(LowSpacePolicy.isDismissed(dismissedAt, now = dismissedAt + sevenDays))
        assertFalse(LowSpacePolicy.isDismissed(null, now = dismissedAt))
    }

    private class StubRepository(private val totalBytes: Long) : StorageRepository {
        override suspend fun totals() = StorageTotals(totalBytes, 0, 0)

        override suspend fun chatUsages() = emptyList<ChatStorageUsage>()

        override suspend fun chatUsage(conversationId: String): ChatStorageUsage? = null

        override suspend fun removeMedia(olderThan: Long, conversationId: String?) = MediaRemoval(0, 0)

        override suspend fun clearChat(conversationId: String) = ClearChatResult(0, 0)

        override suspend fun autoDelete(olderThan: Long) = AutoDeleteResult(MediaRemoval(0, 0), 0)
    }

    @Test
    fun `the banner names what Nyx uses, only while low and not dismissed`() = runTest {
        val space = FakeFreeSpace(total = 64 * gib, free = 500L shl 20)
        val settings = InMemoryStorageSettings()
        val clock = FixedClock(now = 10_000_000_000L)
        val banner = GetLowSpaceBannerUseCase(space, settings, StubRepository(1234), clock)

        assertEquals(1234L, banner()?.nyxBytes)

        // Dismissed: gone for 7 days, back after
        DismissLowSpaceBannerUseCase(settings, clock)()
        assertNull(banner())
        clock.now += TimeUnit.DAYS.toMillis(7)
        assertNotNull(banner())

        // Room again: no banner
        space.free = 40 * gib
        assertNull(banner())
    }
}
