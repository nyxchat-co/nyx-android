package com.nyx.nyxchat.data.attachments.view

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.media.TestMp4
import com.nyx.nyxchat.data.attachments.media.VoiceDraft
import com.nyx.nyxchat.data.attachments.media.VoiceDraftResult
import com.nyx.nyxchat.data.attachments.media.VoiceDrafts
import com.nyx.nyxchat.data.attachments.media.VoiceRecording
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * A voice note still in the composer plays from the file it was encrypted into (`docs/protocols/attachments.md`, "On the device"):
 * the player's data source reaches the draft through [AttachmentViewStore] by its
 * playback id, decrypting with the key the draft keeps in memory, and the id stops resolving the
 * moment the draft is sent, discarded or locked away. Nothing is copied: no plaintext is written
 * anywhere to make it playable.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class DraftPlaybackTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var noBackup: File
    private lateinit var files: AttachmentFileStore
    private lateinit var drafts: VoiceDrafts
    private lateinit var store: AttachmentViewStore
    private var sessionUsable = true
    private var lastRow: AttachmentEntity? = null

    private fun setUp() {
        noBackup = folder.newFolder("no_backup")
        files = AttachmentFileStore({ emptyList() }, Dispatchers.Unconfined, { noBackup })
        drafts = VoiceDrafts(files, BlobCipher(), Dispatchers.Unconfined, sessionOpen = { true })
        store = AttachmentViewStore(
            readItem = { null },
            readThumbnail = { null },
            fileStore = { files },
            session = { sessionUsable },
            readDraft = { id -> drafts.playbackItem(id).also { if (it != null) lastRow = it } },
        )
    }

    @Test
    fun `should read the draft's note back through the data source, decrypted, by its playback id`() = runTest {
        setUp()
        val plaintext = TestMp4.file(mdat = ByteArray(150_000) { (it % 251).toByte() })
        val draft = draft(plaintext)

        val read = readAll(draft.playbackId)

        assertArrayEquals(plaintext, read)
        // The only file under the store is the ciphertext the draft was made with
        assertEquals(listOf(draft.localFile), File(noBackup, "attachments").list()!!.toList())
        assertEquals(emptyList<String>(), File(noBackup, "tmp").list().orEmpty().toList())
    }

    @Test
    fun `should zero the key copy of the row once the data source has opened it`() = runTest {
        setUp()
        val draft = draft(TestMp4.file())
        val source = BlobDataSource.Factory(draft.playbackId, store, BlobCipher()).createDataSource()

        source.open(DataSpec.Builder().setUri(BlobDataSource.uriFor(draft.playbackId)).build())

        assertTrue("the row's key was zeroed", lastRow!!.blobKey!!.all { it.toInt() == 0 })
        // The draft's own key is untouched: it still opens again
        val again = BlobDataSource.Factory(draft.playbackId, store, BlobCipher()).createDataSource()
        again.open(DataSpec.Builder().setUri(BlobDataSource.uriFor(draft.playbackId)).build())
        again.close()
        source.close()
    }

    @Test
    fun `should give the player a row that names the draft and no message`() = runTest {
        setUp()
        val draft = draft(TestMp4.file())

        val row = store.item(draft.playbackId)!!

        assertEquals(draft.playbackId, row.id)
        assertEquals(AttachmentKind.VOICE.name, row.kind)
        assertEquals("audio/mp4", row.mediaType)
        assertEquals(7_400L, row.durationMs)
        assertEquals("", row.messageId)
        assertFalse("the id does not carry the file name", row.id.contains(draft.localFile))
        assertNull(store.item("some-other-item"))
    }

    @Test
    fun `should stop resolving once the draft is discarded or the app locks`() = runTest {
        setUp()
        val discarded = draft(TestMp4.file())
        val locked = draft(TestMp4.file())

        discarded.discard()
        assertNull(store.item(discarded.playbackId))

        drafts.discardAll()
        assertNull(store.item(locked.playbackId))
    }

    @Test
    fun `should stop resolving once the draft is sent`() = runTest {
        setUp()
        val draft = draft(TestMp4.file())

        draft.take()
        assertTrue("still playing while its rows are stored", store.item(draft.playbackId) != null)
        draft.sent()

        assertNull(store.item(draft.playbackId))
    }

    @Test
    fun `should refuse a read once the session is not usable`() = runTest {
        setUp()
        val draft = draft(TestMp4.file())
        sessionUsable = false

        try {
            store.item(draft.playbackId)
            fail("a locked session opens nothing")
        } catch (e: AttachmentViewException) {
            assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, e.reason)
        }
    }

    private suspend fun draft(plaintext: ByteArray): VoiceDraft {
        val recording = VoiceRecording(files.newTmpFile().apply { writeBytes(plaintext) }, 7_400, byteArrayOf(3, 90, 120))
        val result = drafts.finalise(recording)
        assertTrue("$result", result is VoiceDraftResult.Ready)
        return (result as VoiceDraftResult.Ready).draft
    }

    private fun readAll(playbackId: String): ByteArray {
        val source = BlobDataSource.Factory(playbackId, store, BlobCipher()).createDataSource()
        source.open(DataSpec.Builder().setUri(BlobDataSource.uriFor(playbackId)).build())
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(7_001)
        while (true) {
            val count = source.read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) break
            out.write(buffer, 0, count)
        }
        source.close()
        return out.toByteArray()
    }
}
