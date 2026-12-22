package com.nyx.nyxchat.data.attachments.transfer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/**
 * [AutoDownloadCounts] (`docs/protocols/attachments.md`, "On the device"): the day's counts per sender
 * DID outlive the process that took them, only today's are kept, and no DID is stored, only a tag
 * under a key of the day that the next day replaces.
 */
class AutoDownloadCountsTest {

    private companion object {
        const val DAY = 86_400_000L
        const val SENDER = "did:peer:2.Ez6LSsender"
        const val OTHER_SENDER = "did:peer:2.Ez6LSother"
        const val CAP = 3
    }

    private var now = 20_000L * DAY + 5_000
    private val preferences = InMemoryAutoDownloadPreferences()

    private fun counts() = AutoDownloadCounts(preferences, Dispatchers.Unconfined, { now }, SecureRandom())

    @Test
    fun `should take up to the cap and then refuse, counting nothing more`() = runTest {
        // Given
        val counts = counts()

        // When
        val taken = List(CAP + 2) { counts.take(SENDER, CAP) }

        // Then
        assertEquals(listOf(true, true, true, false, false), taken)
    }

    @Test
    fun `should go on from the stored count in a new process on the same day`() = runTest {
        // Given
        repeat(2) { counts().take(SENDER, CAP) }

        // When - each take in a process of its own
        val third = counts().take(SENDER, CAP)
        val fourth = counts().take(SENDER, CAP)

        // Then
        assertTrue(third)
        assertFalse(fourth)
    }

    @Test
    fun `should count each sender on its own`() = runTest {
        // Given
        val counts = counts()
        repeat(CAP) { counts.take(SENDER, CAP) }

        // When / Then
        assertFalse(counts.take(SENDER, CAP))
        assertTrue(counts.take(OTHER_SENDER, CAP))
    }

    @Test
    fun `should start again on the next UTC day, keeping nothing of the day before`() = runTest {
        // Given - the cap reached on one day
        val counts = counts()
        repeat(CAP) { counts.take(SENDER, CAP) }
        counts.take(OTHER_SENDER, CAP)
        val yesterday = preferences.values.values.single()

        // When
        now += DAY
        val taken = counts.take(SENDER, CAP)

        // Then - one sender today, under a new key: yesterday's tags are gone and nothing links them to today's
        assertTrue(taken)
        val today = preferences.values.values.single()
        assertEquals(1, today.substringAfterLast('|').split(',').size)
        val yesterdayTags = yesterday.substringAfterLast('|').split(',').map { it.substringBefore('=') }
        assertFalse(today.substringAfterLast('|').substringBefore('=') in yesterdayTags)
        assertNotEquals(yesterday.split('|')[2], today.split('|')[2])
    }

    @Test
    fun `should store no DID`() = runTest {
        // When
        counts().take(SENDER, CAP)
        counts().take(OTHER_SENDER, CAP)

        // Then
        val stored = preferences.values.entries.joinToString { "${it.key}=${it.value}" }
        assertFalse(SENDER in stored)
        assertFalse(OTHER_SENDER in stored)
        assertFalse("did:" in stored)
    }

    @Test
    fun `should start the day again from a stored value that does not read`() = runTest {
        // Given
        preferences.values["auto_download_counts"] = "1|not a day|key|"

        // When / Then
        assertTrue(counts().take(SENDER, CAP))
        assertTrue(preferences.values.getValue("auto_download_counts").startsWith("1|20000|"))
    }
}
