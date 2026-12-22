package com.nyx.nyxchat.data.attachments

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * The orphan sweep of [AttachmentFileStore] (`docs/protocols/attachments.md`, "On the device"): every file under
 * `noBackupFilesDir/attachments` that no `attachments` row names and no hold keeps is ciphertext
 * whose key is gone, and goes; every file a row names or a voice draft holds stays, with its
 * `.part`. `tmp/` is emptied at the start of a process, before its first file, and never by the
 * sweep.
 */
class AttachmentFileStoreTest {

    @get:Rule
    val noBackup = TemporaryFolder()

    private val referenced = mutableListOf<String>()
    private var databaseReads = 0

    private fun store(names: suspend () -> List<String> = { readReferenced() }) = AttachmentFileStore(
        referencedFileNames = names,
        ioDispatcher = Dispatchers.Unconfined,
        noBackupDir = { noBackup.root },
    )

    private fun readReferenced(): List<String> {
        databaseReads++
        return referenced.toList()
    }

    @Test
    fun `should delete every file no row names and keep the ones a row names`() = runTest {
        // Given one file a row names, its resumable download, and three files nothing names
        val kept = attachmentFile("kept.nyxb")
        val keptPart = attachmentFile("kept.nyxb.part")
        val orphan = attachmentFile("orphan.nyxb")
        val orphanPart = attachmentFile("orphan.nyxb.part")
        val stray = attachmentFile("stray")
        referenced += "kept.nyxb"

        // When
        val deleted = store().sweepOrphanedFiles()

        // Then
        assertEquals(3, deleted)
        assertTrue(kept.isFile)
        assertTrue(keptPart.isFile)
        assertFalse(orphan.exists())
        assertFalse(orphanPart.exists())
        assertFalse(stray.exists())
    }

    @Test
    fun `should leave tmp alone at the sweep, where a voice note can be being recorded`() = runTest {
        // Given - a recording under way as the PIN's first sweep comes, and an orphan
        val store = store()
        val recording = store.newTmpFile().apply { writeText("plaintext") }
        val orphan = attachmentFile("orphan.nyxb")

        // When
        store.sweepOrphanedFiles()

        // Then
        assertTrue(recording.isFile)
        assertFalse(orphan.exists())
    }

    @Test
    fun `should empty tmp at the start, reading no row`() = runTest {
        // Given - plaintext a crash left in tmp
        val leftover = File(noBackup.newFolder("tmp"), "voice.m4a").apply { writeText("plaintext") }
        val nested = File(noBackup.newFolder("tmp", "camera"), "raw.mp4").apply { writeText("plaintext") }

        // When
        store().emptyTmpAtStart()

        // Then
        assertFalse(leftover.exists())
        assertFalse(nested.exists())
        assertTrue("tmp itself stays for the next preparation", File(noBackup.root, "tmp").isDirectory)
        assertEquals(0, databaseReads)
    }

    @Test
    fun `should empty tmp at its first file when the start has not yet, and never again after`() = runTest {
        // Given - a leftover, and a recording that starts before the start's emptying runs
        val leftover = File(noBackup.newFolder("tmp"), "voice.m4a").apply { writeText("plaintext") }
        val store = store()
        val recording = store.newTmpFile().apply { writeText("plaintext") }
        assertFalse("the first file empties tmp", leftover.exists())

        // When - the start's emptying comes late, and a second recording starts
        store.emptyTmpAtStart()
        val second = store.newTmpFile().apply { writeText("plaintext") }
        store.emptyTmpAtStart()

        // Then - neither recording of this process goes
        assertTrue(recording.isFile)
        assertTrue(second.isFile)
    }

    @Test
    fun `should give a transcode its own file under tmp, emptied first like a recording's, and emptied at the lock`() = runTest {
        // Given - a leftover of a crashed transcode
        val leftover = File(noBackup.newFolder("tmp"), "crashed.mp4").apply { writeText("plaintext") }
        val store = store()

        // When
        val transcoding = store.newTmpVideoFile().apply { writeText("plaintext") }
        val recording = store.newTmpFile()

        // Then - a fresh MP4 name under tmp/, after the leftover went
        assertFalse(leftover.exists())
        assertEquals(File(noBackup.root, "tmp"), transcoding.parentFile)
        assertTrue(transcoding.name.endsWith(".mp4"))
        assertTrue(transcoding.name != recording.name)

        // When - the lock comes
        store.emptyTmp()

        // Then
        assertFalse(transcoding.exists())
        assertEquals(0, databaseReads)
    }

    @Test
    fun `should leave a held file to its writer, also after the lock arms the sweep`() = runTest {
        // Given - a PIN's sweep, then a voice draft no row names yet, held, and an orphan
        val store = store()
        store.sweepOrphanedFiles()
        store.hold("draft.nyxb")
        val draft = attachmentFile("draft.nyxb")
        val draftPart = attachmentFile("draft.nyxb.part")
        val orphan = attachmentFile("orphan.nyxb")
        store.armNextSweep()

        // When
        val deleted = store.sweepOrphanedFiles()

        // Then
        assertEquals(1, deleted)
        assertTrue(draft.isFile)
        assertTrue(draftPart.isFile)
        assertFalse(orphan.exists())
    }

    @Test
    fun `should leave a file whose row is stored and hold ended while the sweep reads the rows`() = runTest {
        // Given - a draft being sent: its row is stored too late for the sweep's read to see it,
        // and its hold ends during that read
        lateinit var store: AttachmentFileStore
        store = store {
            store.release("draft.nyxb")
            emptyList()
        }
        store.hold("draft.nyxb")
        val draft = attachmentFile("draft.nyxb")

        // When
        val deleted = store.sweepOrphanedFiles()

        // Then - the holds were read before the rows, so it was still held
        assertEquals(0, deleted)
        assertTrue(draft.isFile)
    }

    @Test
    fun `should sweep a file once its hold is released`() = runTest {
        // Given - a hold that ended while its file stayed
        val store = store()
        store.hold("draft.nyxb")
        val draft = attachmentFile("draft.nyxb")
        store.release("draft.nyxb")

        // When
        val deleted = store.sweepOrphanedFiles()

        // Then
        assertEquals(1, deleted)
        assertFalse(draft.exists())
    }

    @Test
    fun `should sweep once per process`() = runTest {
        // Given a store that has swept already
        val store = store()
        store.sweepOrphanedFiles()

        // When a file appears that no row names yet, and the next PIN asks for a sweep again
        val draft = attachmentFile("voice-draft.nyxb")
        val deleted = store.sweepOrphanedFiles()

        // Then the second call leaves it alone
        assertEquals(0, deleted)
        assertTrue(draft.isFile)
    }

    @Test
    fun `should sweep again after the lock arms it, reading nothing at the lock`() = runTest {
        // Given a store that swept at the PIN, then a voice draft the lock drops
        val store = store()
        store.sweepOrphanedFiles()
        val draft = attachmentFile("voice-draft.nyxb")
        attachmentFile("kept.nyxb")
        referenced += "kept.nyxb"
        val readsBefore = databaseReads

        // When - the lock arms the next sweep
        store.armNextSweep()

        // Then - nothing read, nothing deleted
        assertEquals(readsBefore, databaseReads)
        assertTrue(draft.isFile)

        // When - the next PIN
        val deleted = store.sweepOrphanedFiles()

        // Then - it sweeps, though this process swept before, and only once
        assertEquals(1, deleted)
        assertFalse(draft.exists())
        assertTrue(File(File(noBackup.root, "attachments"), "kept.nyxb").isFile)
        attachmentFile("another-draft.nyxb")
        assertEquals(0, store.sweepOrphanedFiles())
    }

    @Test
    fun `should tell this device's own copy from a picked URI in an item's source`() {
        assertTrue(AttachmentFileStore.isLocalFileName("1f0c2b9e-7d3a-4e8b-9c11-2a6f4d5e8b70.nyxb"))
        listOf("content://com.example.documents/document/42", "content:x", "a/b.nyxb", "", ".", "..").forEach { source ->
            assertFalse(source, AttachmentFileStore.isLocalFileName(source))
        }
    }

    @Test
    fun `should say whether a file is there under its name only`() = runTest {
        // Given
        attachmentFile("kept.nyxb")
        val store = store()

        // When / Then
        assertTrue(store.exists("kept.nyxb"))
        assertFalse(store.exists("gone.nyxb"))
        assertFalse(store.exists("../kept.nyxb"))
    }

    @Test
    fun `should not read the database when there is no attachment file`() = runTest {
        // When
        val deleted = store().sweepOrphanedFiles()

        // Then
        assertEquals(0, deleted)
        assertEquals(0, databaseReads)
    }

    @Test
    fun `should delete nothing and sweep again later when the database read fails`() = runTest {
        // Given a read that fails the first time
        val file = attachmentFile("kept.nyxb")
        var attempts = 0
        val store = store {
            attempts++
            if (attempts == 1) throw IOException("database unavailable")
            listOf("kept.nyxb")
        }

        // When
        val failure = runCatching { store.sweepOrphanedFiles() }.exceptionOrNull()

        // Then nothing went, and the next call still sweeps
        assertTrue(failure is IOException)
        assertTrue(file.isFile)
        assertEquals(0, store.sweepOrphanedFiles())
        assertEquals(2, attempts)
        assertTrue(file.isFile)
    }

    @Test
    fun `should delete nothing and sweep again later when the sweep is cancelled`() = runTest {
        // Given a sweep whose database read is still running when the app locks
        val orphan = attachmentFile("orphan.nyxb")
        val reading = CompletableDeferred<Unit>()
        var attempts = 0
        val store = store {
            attempts++
            if (attempts == 1) {
                reading.complete(Unit)
                awaitCancellation()
            }
            emptyList()
        }
        val sweep = launch { store.sweepOrphanedFiles() }
        reading.await()

        // When
        sweep.cancelAndJoin()

        // Then nothing went, and the next call still sweeps
        assertTrue(orphan.isFile)
        assertEquals(1, store.sweepOrphanedFiles())
        assertFalse(orphan.exists())
    }

    @Test
    fun `should name files with a random local id and never reuse one`() {
        // When
        val store = store()
        val first = store.newLocalFileName()
        val second = store.newLocalFileName()

        // Then
        assertTrue(first, first.matches(Regex("[0-9a-f-]{36}\\.nyxb")))
        assertTrue(first != second)
        assertEquals(File(File(noBackup.root, "attachments"), first), store.fileFor(first))
    }

    @Test
    fun `should refuse a name that leaves the attachments directory`() {
        val store = store()

        listOf("../escape.nyxb", "a/b.nyxb", "", ".", "..").forEach { name ->
            assertThrows(name, IllegalArgumentException::class.java) { store.fileFor(name) }
        }
    }

    private fun attachmentFile(name: String): File {
        val directory = File(noBackup.root, "attachments").apply { mkdirs() }
        return File(directory, name).apply { writeBytes(byteArrayOf(1, 2, 3)) }
    }
}
