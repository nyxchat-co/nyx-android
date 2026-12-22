package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.database.entity.InboxState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Pins the SQL and the transactions behind [InboxJournalDao] against a real in-memory database:
 * the admission that takes a frame in once, the key on (sender, message id), the settling
 * writes, and the prune of the settled rows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class InboxJournalDaoTest {

    private lateinit var database: TestAppDatabase
    private lateinit var dao: InboxJournalDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.inboxJournalDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun row(
        digest: String = "digest-1",
        sender: String = "did:peer:2.EzSender",
        id: String = "m-1",
        at: Long = 1_000L,
    ) = InboxJournalEntity(frameDigest = digest, senderDid = sender, messageId = id, payload = "{\"id\":\"$id\"}", state = InboxState.PENDING.name, attempts = 0, receivedAt = at)

    @Test
    fun `admit writes a new frame as PENDING with its payload`() = runTest {
        // When
        val admission = dao.admit(row())

        // Then
        assertTrue(admission.isNew)
        val stored = dao.get("digest-1")
        assertEquals(InboxState.PENDING.name, stored?.state)
        assertEquals("{\"id\":\"m-1\"}", stored?.payload)
        // The run about to start is counted as the row is written
        assertEquals(1, stored?.attempts)
        assertEquals(1, admission.row.attempts)
    }

    @Test
    fun `admit finds the row of a frame it already holds and leaves it as it is`() = runTest {
        // Given - a frame that went DONE
        dao.admit(row())
        dao.markDone("digest-1")

        // When - the same frame is admitted again, as a redelivery does
        val again = dao.admit(row())

        // Then - the DONE row comes back untouched, with no payload to run
        assertFalse(again.isNew)
        assertEquals(InboxState.DONE.name, again.row.state)
        assertNull(again.row.payload)
        assertEquals(1, dao.count())
    }

    @Test
    fun `admit claims a run on a PENDING row it finds, by digest or by sender and id`() = runTest {
        // Given - a frame whose first run was counted
        dao.admit(row(digest = "digest-1"))

        // When - it is redelivered as it was, then repacked
        val redelivered = dao.admit(row(digest = "digest-1"))
        val repacked = dao.admit(row(digest = "digest-2"))

        // Then - each is a further run of the same row
        assertEquals(2, redelivered.row.attempts)
        assertEquals(3, repacked.row.attempts)
        assertEquals(3, dao.get("digest-1")?.attempts)
        assertEquals(1, dao.count())
    }

    @Test
    fun `admit finds the row of the same sender and message id under another digest`() = runTest {
        // Given
        dao.admit(row(digest = "digest-1"))

        // When - the same sender packs the same message again, so the frame differs
        val again = dao.admit(row(digest = "digest-2"))

        // Then
        assertFalse(again.isNew)
        assertEquals("digest-1", again.row.frameDigest)
        assertEquals(1, dao.count())
    }

    @Test
    fun `admit keeps the message ids of two senders apart`() = runTest {
        // Given - a sender holds m-1
        dao.admit(row(digest = "digest-1", sender = "did:peer:2.EzA"))

        // When - another sender sends a message with the same id
        val other = dao.admit(row(digest = "digest-2", sender = "did:peer:2.EzB"))

        // Then - it is its own row, and the first sender's is untouched
        assertTrue(other.isNew)
        assertEquals(2, dao.count())
        assertEquals("did:peer:2.EzA", dao.getByMessage("did:peer:2.EzA", "m-1")?.senderDid)
        assertEquals("digest-2", dao.getByMessage("did:peer:2.EzB", "m-1")?.frameDigest)
    }

    @Test
    fun `markDone settles the row and drops its payload`() = runTest {
        // Given
        dao.admit(row())

        // When
        val changed = dao.markDone("digest-1")

        // Then
        assertEquals(1, changed)
        assertEquals(InboxState.DONE.name, dao.get("digest-1")?.state)
        assertNull(dao.get("digest-1")?.payload)
    }

    @Test
    fun `recordFailure marks the row DEAD once the fifth run is spent`() = runTest {
        // Given - the first run, counted by admit
        dao.admit(row())

        // When - four runs fail, each followed by the claim of the next
        repeat(4) { run ->
            val failed = dao.recordFailure("digest-1", maxAttempts = 5)
            assertEquals(run + 1, failed?.attempts)
            assertEquals(InboxState.PENDING.name, failed?.state)
            dao.claim("digest-1")
        }
        val last = dao.recordFailure("digest-1", maxAttempts = 5)

        // Then - the fifth failed run ends it
        assertEquals(5, last?.attempts)
        assertEquals(InboxState.DEAD.name, last?.state)
        assertNull(last?.payload)
        // And a settled row takes no further failure
        assertNull(dao.recordFailure("digest-1", maxAttempts = 5))
    }

    @Test
    fun `claim counts a run, and gives up on a row whose attempts are all spent without running it`() = runTest {
        // Given - a row that has run four times
        dao.admit(row())
        repeat(3) { dao.claim("digest-1") }
        assertEquals(4, dao.get("digest-1")?.attempts)

        // When - the fifth run is claimed, and then a sixth, because the fifth never returned
        val fifth = dao.claim("digest-1")
        val sixth = dao.claim("digest-1")

        // Then - the fifth runs; the sixth finds nothing left to spend and the row is DEAD
        assertEquals(5, fifth?.attempts)
        assertEquals(InboxState.PENDING.name, fifth?.state)
        assertEquals(InboxState.DEAD.name, sixth?.state)
        assertNull(sixth?.payload)
        assertEquals(emptyList<InboxJournalEntity>(), dao.pending())
    }

    @Test
    fun `claim leaves a settled row as it is and finds nothing for an unknown digest`() = runTest {
        // Given
        dao.admit(row())
        dao.markDone("digest-1")

        // When / Then
        assertEquals(InboxState.DONE.name, dao.claim("digest-1")?.state)
        assertEquals(1, dao.get("digest-1")?.attempts)
        assertNull(dao.claim("unknown"))
    }

    @Test
    fun `releaseAttempt gives a PENDING row its attempt back and never goes below zero or touches a settled row`() = runTest {
        // Given
        dao.admit(row())

        // When / Then
        assertEquals(1, dao.releaseAttempt("digest-1"))
        assertEquals(0, dao.get("digest-1")?.attempts)
        assertEquals(0, dao.releaseAttempt("digest-1"))
        assertEquals(0, dao.get("digest-1")?.attempts)

        dao.claim("digest-1")
        dao.markDone("digest-1")
        assertEquals(0, dao.releaseAttempt("digest-1"))
        assertEquals(1, dao.get("digest-1")?.attempts)
    }

    @Test
    fun `pending lists the unsettled rows in the order they were taken in`() = runTest {
        // Given
        dao.admit(row(digest = "d-1", id = "m-1"))
        dao.admit(row(digest = "d-2", id = "m-2"))
        dao.admit(row(digest = "d-3", id = "m-3"))
        dao.markDone("d-2")

        // When / Then
        assertEquals(listOf("m-1", "m-3"), dao.pending().map { it.messageId })
    }

    @Test
    fun `pruneSettledBefore deletes only settled rows strictly older than the cutoff`() = runTest {
        // Given - settled rows before, at and after the cutoff, and a PENDING row far before it
        dao.admit(row(digest = "old-done", id = "a", at = 1_000L))
        dao.markDone("old-done")
        dao.admit(row(digest = "old-dead", id = "b", at = 2_000L))
        dao.markDead("old-dead")
        dao.admit(row(digest = "at-cutoff", id = "c", at = 5_000L))
        dao.markDone("at-cutoff")
        dao.admit(row(digest = "new-done", id = "d", at = 9_000L))
        dao.markDone("new-done")
        dao.admit(row(digest = "old-pending", id = "e", at = 10L))

        // When
        val deleted = dao.pruneSettledBefore(5_000L)

        // Then - the two old settled rows went; the PENDING row stays whatever its age
        assertEquals(2, deleted)
        assertNull(dao.get("old-done"))
        assertNull(dao.get("old-dead"))
        assertNotNull(dao.get("at-cutoff"))
        assertNotNull(dao.get("new-done"))
        assertNotNull(dao.get("old-pending"))
    }
}
