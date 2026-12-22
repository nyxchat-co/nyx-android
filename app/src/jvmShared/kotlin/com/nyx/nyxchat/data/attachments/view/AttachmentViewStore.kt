package com.nyx.nyxchat.data.attachments.view

import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.media.VoiceDraft
import com.nyx.nyxchat.data.attachments.media.VoiceDrafts
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import dagger.Lazy
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What viewing reads (`docs/protocols/attachments.md`, "On the device"): an item's row and its thumbnail, and the files its
 * row names under `noBackupFilesDir/attachments`.
 *
 * The DAO and the file store come through [Lazy], so building this builds neither: the app's Coil
 * ImageLoader holds it from the first image the app loads, which can be before any PIN. Every read
 * checks the session first (`sessionUsable`, `docs/protocols/push.md`, "What a woken app does") and throws
 * [AttachmentViewException] with [AttachmentViewException.Reason.SESSION_CLOSED] once it is not
 * usable, so a request or a player that runs past the app lock opens nothing.
 */
@Singleton
class AttachmentViewStore internal constructor(
    private val readItem: suspend (String) -> AttachmentEntity?,
    private val readThumbnail: suspend (String) -> ByteArray?,
    private val fileStore: () -> AttachmentFileStore,
    private val session: SessionUsableCheck,
    /** The row of a voice note the composer holds, by its playback id; null for anything else. */
    private val readDraft: (String) -> AttachmentEntity? = { null },
) {

    @Inject
    constructor(
        attachmentDao: Lazy<AttachmentDao>,
        fileStore: Lazy<AttachmentFileStore>,
        session: SessionUsableCheck,
        drafts: Lazy<VoiceDrafts>,
    ) : this(
        readItem = { attachmentId -> attachmentDao.get().getAttachment(attachmentId) },
        readThumbnail = { attachmentId -> attachmentDao.get().getPreview(attachmentId)?.thumb },
        fileStore = { fileStore.get() },
        session = session,
        // Only a draft's id wakes VoiceDrafts, which the Coil loader's early reads must not build
        readDraft = { playbackId -> if (playbackId.startsWith(VoiceDraft.PLAYBACK_PREFIX)) drafts.get().playbackItem(playbackId) else null },
    )

    /**
     * The item's row, key columns included, or null when there is none. A voice note still in the
     * composer has no row: its draft answers, so it plays from the file it was encrypted into and
     * nothing is written anywhere else.
     */
    suspend fun item(attachmentId: String): AttachmentEntity? {
        requireSession()
        return readDraft(attachmentId) ?: readItem(attachmentId)
    }

    /** The item's stored thumbnail, or null when it has none. */
    suspend fun thumbnail(attachmentId: String): ByteArray? {
        requireSession()
        return readThumbnail(attachmentId)
    }

    /** The finished file [localFile] names. */
    fun fileFor(localFile: String): File = fileStore().fileFor(localFile)

    /** The `.part` of [localFile], while its download runs. */
    fun partialFileFor(localFile: String): File = fileStore().partialFileFor(localFile)

    /**
     * Throws [AttachmentViewException] with [AttachmentViewException.Reason.SESSION_CLOSED] when
     * the session is not usable, for a read that goes on with a key after its row was read.
     */
    fun requireSession() {
        if (!session.checkSessionUsable()) throw AttachmentViewException(AttachmentViewException.Reason.SESSION_CLOSED)
    }
}

/** How much of its object an item's file holds for viewing. */
internal enum class Readability {
    /** The whole object: a verified download, or the copy this device encrypted and sent. */
    WHOLE,

    /** A download in progress: its `.part` grows, and becomes the finished file when it is verified. */
    GROWING,

    /** Nothing to read: not downloaded, expired, corrupt, refused, or still being prepared. */
    NONE,
}

/** What this item's file holds for viewing; nothing without a key. */
internal fun AttachmentEntity.readability(): Readability {
    if (blobKey == null) return Readability.NONE
    return when (transferState) {
        TransferState.DOWNLOADING.name -> Readability.GROWING
        in WHOLE_STATES -> if (localFile != null) Readability.WHOLE else Readability.NONE
        else -> Readability.NONE
    }
}

/**
 * The states whose file is the whole object: a received item once verified, and a sent item from
 * its encryption on, a failed send included, since the file is written in full before the key is
 * stored.
 */
private val WHOLE_STATES = setOf(
    TransferState.AVAILABLE.name,
    TransferState.ENCRYPTED.name,
    TransferState.UPLOADING.name,
    TransferState.UPLOADED.name,
    TransferState.FAILED.name,
)
