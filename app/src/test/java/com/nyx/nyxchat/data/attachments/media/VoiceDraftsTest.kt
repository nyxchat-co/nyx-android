package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.crypto.BlobBuckets
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * [VoiceDrafts] and [VoiceDraft] (`docs/protocols/attachments.md`, "On the device"): a finished recording
 * is guarded, encrypted at once under a fresh key into `attachments/<local uuid>.nyxb`, and its
 * plaintext deleted, also when anything fails or the work is cancelled; the draft keeps the key in
 * memory, gives it to a send, and on [VoiceDraft.discard] deletes the file and zeroes the key. The
 * app lock does the same to every draft ([VoiceDrafts.discardAll]), and a note finalised across a
 * lock or while the session is locked is not kept. A draft's file is held from the sweep while the
 * draft lives; one a dead process left is an orphan the next process's sweep deletes.
 */
class VoiceDraftsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var noBackup: File
    private lateinit var files: AttachmentFileStore
    private val referenced = mutableListOf<String>()
    private val keys = mutableListOf<ByteArray>()
    private var onNewKey: () -> Unit = {}

    /** Whether a session a PIN opened runs unlocked. */
    private var sessionOpen = true

    private val attachments get() = File(noBackup, "attachments")
    private val tmp get() = File(noBackup, "tmp")

    @Before
    fun setUp() {
        noBackup = folder.newFolder("no_backup")
        files = fileStore()
    }

    /** The file store of a process, with no hold yet. */
    private fun fileStore() = AttachmentFileStore({ referenced.toList() }, Dispatchers.Unconfined, { noBackup })

    private fun drafts(newKey: () -> ByteArray = { ByteArray(NyxBlob.KEY_SIZE) { (it + 1).toByte() } }) = VoiceDrafts(
        files,
        BlobCipher(),
        Dispatchers.Unconfined,
        sessionOpen = { sessionOpen },
        newKey = {
            onNewKey()
            newKey().also { keys += it }
        },
    )

    private fun recording(bytes: ByteArray = TestMp4.file(), durationMs: Long = 7_400, waveform: ByteArray = byteArrayOf(3, 90, 200.toByte())) = VoiceRecording(files.newTmpFile().apply { writeBytes(bytes) }, durationMs, waveform)

    private suspend fun ready(recording: VoiceRecording = recording()): VoiceDraft {
        val result = drafts().finalise(recording)
        assertTrue("$result", result is VoiceDraftResult.Ready)
        return (result as VoiceDraftResult.Ready).draft
    }

    private fun VoiceDraft.file() = File(attachments, localFile)

    private fun ByteArray.isZero() = all { it.toInt() == 0 }

    // finalise

    @Test
    fun `should encrypt the note into a new attachment file under a fresh key and delete the plaintext`() = runTest {
        // Given
        val plaintext = TestMp4.file(mdat = ByteArray(5_000) { (it % 251).toByte() })
        val recording = recording(plaintext)

        // When
        val draft = ready(recording)

        // Then - a .nyxb under attachments/ named by a random local id, and no plaintext anywhere
        assertTrue(draft.localFile.endsWith(".nyxb"))
        assertTrue(draft.file().isFile)
        assertFalse(recording.file.exists())
        assertEquals(emptyList<String>(), tmp.list().orEmpty().toList())
        assertEquals(listOf(draft.localFile), attachments.list()!!.toList())

        // ...the object as it goes on the wire: the padded size, its length, and it decrypts under the key
        val taken = assertNotNullTaken(draft)
        assertEquals(plaintext.size.toLong(), taken.size)
        assertEquals(BlobBuckets.pad(plaintext.size.toLong()), taken.paddedSize)
        assertEquals(NyxBlob.ciphertextSize(taken.paddedSize), draft.file().length())
        val decrypted = ByteArrayOutputStream().also { out -> draft.file().inputStream().use { BlobCipher().decrypt(it, out, taken.key, taken.size, taken.paddedSize, taken.digest) } }
        assertArrayEquals(plaintext, decrypted.toByteArray())
        assertArrayEquals(keys.single(), taken.key)

        // ...and what the composer shows
        assertEquals(7_400L, draft.durationMs)
        assertArrayEquals(byteArrayOf(3, 90, 200.toByte()), draft.waveform)
    }

    @Test
    fun `should use a fresh key for every note`() = runTest {
        // Given - the platform's key source
        val drafts = VoiceDrafts(files, BlobCipher(), Dispatchers.Unconfined, sessionOpen = { true })

        // When
        val first = (drafts.finalise(recording()) as VoiceDraftResult.Ready).draft
        val second = (drafts.finalise(recording()) as VoiceDraftResult.Ready).draft

        // Then
        assertFalse(first.take()!!.key.contentEquals(second.take()!!.key))
        assertTrue(first.localFile != second.localFile)
    }

    @Test
    fun `should refuse a note the guard refuses, keeping nothing`() = runTest {
        // Given - the clock in mvhd, and a udta box
        val stamped = recording(TestMp4.file(mvhd = TestMp4.mvhd(creation = 3_874_127_238)))
        val located = recording(TestMp4.insertInto(TestMp4.file(), "moov", TestMp4.container("udta", TestMp4.box("©xyz", "+48.85+002.29/".toByteArray()))))

        // When / Then
        for (recording in listOf(stamped, located)) {
            assertEquals(VoiceDraftResult.Failed(VoiceDraftFailure.GUARD), drafts().finalise(recording))
            assertFalse(recording.file.exists())
        }
        assertEquals(emptyList<String>(), attachments.list().orEmpty().toList())
        assertEquals("no key was made for either", 0, keys.size)
        assertNoHold()
    }

    @Test
    fun `should refuse a duration or a waveform the descriptor does not take, keeping nothing`() = runTest {
        val cases = listOf(
            recording(durationMs = 0),
            recording(durationMs = 1_800_001),
            recording(waveform = ByteArray(0)),
            recording(waveform = ByteArray(101)),
        )

        for (recording in cases) {
            assertEquals(VoiceDraftResult.Failed(VoiceDraftFailure.INVALID), drafts().finalise(recording))
            assertFalse(recording.file.exists())
        }
        assertEquals(emptyList<String>(), attachments.list().orEmpty().toList())
    }

    @Test
    fun `should delete the plaintext and the partial file and zero the key when the ciphertext cannot be written`() = runTest {
        // Given - attachments/ is a file, so nothing can be written under it
        attachments.writeText("not a directory")
        val recording = recording()

        // When
        val result = drafts().finalise(recording)

        // Then
        assertEquals(VoiceDraftResult.Failed(VoiceDraftFailure.STORAGE), result)
        assertFalse(recording.file.exists())
        assertTrue(keys.single().isZero())
        assertNoHold()
    }

    @Test
    fun `should delete the plaintext and the partial file and zero the key when the encryption throws`() = runTest {
        // Given - a key the cipher refuses
        val recording = recording()

        // When
        assertThrows(IllegalArgumentException::class.java) { kotlinx.coroutines.runBlocking { drafts(newKey = { ByteArray(31) { 9 } }).finalise(recording) } }

        // Then
        assertFalse(recording.file.exists())
        assertEquals(emptyList<String>(), attachments.list().orEmpty().toList())
        assertTrue(keys.single().isZero())
        assertNoHold()
    }

    @Test
    fun `should delete the plaintext and the partial file and zero the key when cancelled while encrypting`() = runTest {
        // Given - the caller is cancelled as the key is made, before the first read
        val recording = recording(TestMp4.file(mdat = ByteArray(300_000) { 1 }))
        lateinit var job: Job
        onNewKey = { job.cancel() }

        // When
        job = launch { drafts().finalise(recording) }
        advanceUntilIdle()

        // Then
        assertTrue(job.isCancelled)
        assertFalse(recording.file.exists())
        assertEquals(emptyList<String>(), attachments.list().orEmpty().toList())
        assertTrue(keys.single().isZero())
        assertNoHold()
    }

    // the draft

    @Test
    fun `should delete the file and zero the key when discarded`() = runTest {
        // Given
        val draft = ready()
        val key = keys.single()
        assertFalse(key.isZero())

        // When
        draft.discard()

        // Then
        assertFalse(draft.file().exists())
        assertTrue(key.isZero())
        assertNull("a discarded draft cannot be sent", draft.take())
        assertNoHold()
        draft.discard()
    }

    @Test
    fun `should hand a send the key and leave the file to the row once it is stored`() = runTest {
        // Given
        val draft = ready()
        val key = keys.single()

        // When - the rows are stored
        val taken = assertNotNullTaken(draft)
        assertNull("one send at a time", draft.take())
        draft.sent()

        // Then - the draft's own key goes, and a discard leaves the row's file alone
        assertTrue(key.isZero())
        assertFalse("the row's copy", taken.key.isZero())
        draft.discard()
        assertTrue(draft.file().isFile)
        assertNull(draft.take())
    }

    @Test
    fun `should give the draft back when the rows are not stored`() = runTest {
        // Given
        val draft = ready()
        draft.take()

        // When
        draft.notSent()

        // Then - it can be sent again, or discarded
        assertTrue(draft.file().isFile)
        assertNotNullTaken(draft)
    }

    @Test
    fun `should discard a draft whose send fails after a discard came meanwhile, and keep one whose send succeeded`() = runTest {
        // Given - two drafts being sent, each discarded meanwhile
        val failing = ready()
        val succeeding = ready()
        failing.take()
        succeeding.take()
        failing.discard()
        succeeding.discard()
        assertTrue("nothing goes while the rows are being stored", failing.file().isFile && succeeding.file().isFile)

        // When
        failing.notSent()
        succeeding.sent()

        // Then
        assertFalse(failing.file().exists())
        assertTrue(keys[0].isZero())
        assertTrue(succeeding.file().isFile)
    }

    @Test
    fun `should not send a draft whose file is gone, and zero its key`() = runTest {
        // Given
        val draft = ready()
        val key = keys.single()
        draft.file().delete()

        // When / Then
        assertNull(draft.take())
        assertTrue(key.isZero())
        assertNull(draft.take())
    }

    // the app lock

    @Test
    fun `should zero every draft's key and delete its file at the lock`() = runTest {
        // Given - two drafts the composer holds, and one it discarded already
        val drafts = drafts()
        val first = (drafts.finalise(recording()) as VoiceDraftResult.Ready).draft
        val second = (drafts.finalise(recording()) as VoiceDraftResult.Ready).draft
        val discarded = (drafts.finalise(recording()) as VoiceDraftResult.Ready).draft
        discarded.discard()

        // When
        drafts.discardAll()

        // Then
        assertTrue(keys.all { it.isZero() })
        assertEquals(emptyList<String>(), attachments.list().orEmpty().toList())
        assertNull(first.take())
        assertNull(second.take())
        assertNoHold()
        drafts.discardAll()
    }

    @Test
    fun `should let a draft being sent at the lock go when its rows are not stored, and stay with its message when they are`() = runTest {
        // Given - two drafts being sent as the app locks
        val drafts = drafts()
        val failing = (drafts.finalise(recording()) as VoiceDraftResult.Ready).draft
        val succeeding = (drafts.finalise(recording()) as VoiceDraftResult.Ready).draft
        failing.take()
        val taken = succeeding.take()!!

        // When
        drafts.discardAll()
        assertTrue("nothing goes while the rows are being stored", failing.file().isFile && succeeding.file().isFile)
        failing.notSent()
        succeeding.sent()
        referenced += succeeding.localFile

        // Then - the one not stored is gone; the message owns the other, which the sweep keeps
        assertFalse(failing.file().exists())
        assertTrue(keys[0].isZero())
        assertTrue(keys[1].isZero())
        assertFalse("the row's copy", taken.key.isZero())
        files.armNextSweep()
        assertEquals(0, files.sweepOrphanedFiles())
        assertTrue(succeeding.file().isFile)
    }

    @Test
    fun `should keep nothing of a note being encrypted when the app locks`() = runTest {
        // Given - the lock comes as the key is made, with a PIN right after it
        val drafts = drafts()
        val recording = recording()
        onNewKey = { drafts.discardAll() }

        // When
        val result = drafts.finalise(recording)

        // Then - no draft, no file, no plaintext, the key zeroed
        assertEquals(VoiceDraftResult.Failed(VoiceDraftFailure.LOCKED), result)
        assertFalse(recording.file.exists())
        assertEquals(emptyList<String>(), attachments.list().orEmpty().toList())
        assertTrue(keys.single().isZero())
        assertNoHold()
    }

    @Test
    fun `should keep nothing of a note whose session locks before it is handed over`() = runTest {
        // Given - the session locks while the note is encrypted, its cleanup not yet run
        val recording = recording()
        onNewKey = { sessionOpen = false }

        // When
        val result = drafts().finalise(recording)

        // Then
        assertEquals(VoiceDraftResult.Failed(VoiceDraftFailure.LOCKED), result)
        assertFalse(recording.file.exists())
        assertEquals(emptyList<String>(), attachments.list().orEmpty().toList())
        assertTrue(keys.single().isZero())
        assertNoHold()
    }

    @Test
    fun `should not encrypt a note while the session is locked, deleting its plaintext`() = runTest {
        // Given - a recording a stop handed over as the app locked
        sessionOpen = false
        val recording = recording()

        // When
        val result = drafts().finalise(recording)

        // Then
        assertEquals(VoiceDraftResult.Failed(VoiceDraftFailure.LOCKED), result)
        assertFalse(recording.file.exists())
        assertEquals(emptyList<String>(), attachments.list().orEmpty().toList())
        assertEquals("no key was made", 0, keys.size)
    }

    // the sweep

    @Test
    fun `should keep a draft's file from the sweep while it lives, also one made after the lock armed it`() = runTest {
        // Given - the sweep armed, as at a lock and at the start of a process, then a draft made
        // before the PIN's sweep runs, and one sent
        files.armNextSweep()
        val open = ready()
        val sent = ready()
        sent.take()
        sent.sent()
        referenced += sent.localFile

        // When - the PIN's sweep, once Navia is open
        val deleted = files.sweepOrphanedFiles()

        // Then - both stay, and the draft can still be sent
        assertEquals(0, deleted)
        assertTrue(open.file().isFile)
        assertTrue(sent.file().isFile)
        assertNotNullTaken(open)
    }

    @Test
    fun `should end a draft's hold once it is sent, leaving its file to the rows`() = runTest {
        // Given - one draft sent, whose row this test does not name, and one being sent
        val sent = ready()
        sent.take()
        sent.sent()
        val sending = ready()
        sending.take()

        // When
        files.armNextSweep()
        files.sweepOrphanedFiles()

        // Then - the sent one is the rows' to keep now; the one being sent is still held
        assertFalse(sent.file().exists())
        assertTrue(sending.file().isFile)
    }

    @Test
    fun `should leave the draft of a process that died to the next process's sweep, and keep one a row names`() = runTest {
        // Given - one draft the process died with, one sent
        val dropped = ready()
        val sent = ready()
        sent.take()
        sent.sent()
        referenced += sent.localFile

        // When - the next process's first sweep
        val deleted = fileStore().sweepOrphanedFiles()

        // Then
        assertEquals(1, deleted)
        assertFalse(dropped.file().exists())
        assertTrue(sent.file().isFile)
    }

    /** No draft holds a name in the file store any more. */
    private fun assertNoHold() {
        val held = AttachmentFileStore::class.java.getDeclaredField("held").apply { isAccessible = true }.get(files) as Set<*>
        assertEquals(emptySet<Any>(), held.toSet())
    }

    private fun assertNotNullTaken(draft: VoiceDraft): VoiceDraft.Taken = draft.take().also { assertNotNull("the draft was not taken", it) }!!
}
