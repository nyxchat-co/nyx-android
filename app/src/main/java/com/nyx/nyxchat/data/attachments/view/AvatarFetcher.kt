@file:OptIn(ExperimentalCoilApi::class)

package com.nyx.nyxchat.data.attachments.view

import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.CachePolicy
import coil3.request.Options
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.data.attachments.decode.DecodeKind
import com.nyx.nyxchat.data.attachments.decode.ImageFormat
import com.nyx.nyxchat.data.local.database.dao.AvatarDao
import com.nyx.nyxchat.data.local.database.dao.ContactPictureDao
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.model.AvatarRef
import dagger.Lazy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coil's fetcher factory for [AvatarRef]: a profile picture, read from the one table the ref names
 * (there is no falling back from one to another) and handed to the isolated decoder as [DecodeKind.LINK_PREVIEW], the kind of the same 256 px, 32 768 byte JPEG.
 *
 * The bytes came from a contact or a group's creator, so they are untrusted: only a JPEG is passed
 * on, and nothing here decodes a pixel. As for the other attachment images, a request that would
 * allow Coil's disk cache gets no fetcher, and the session is checked before the row is read. The
 * DAOs are reached through [Lazy], so building this builds no database before the PIN.
 */
@Singleton
class AvatarFetcher @Inject constructor(
    private val dao: Lazy<AvatarDao>,
    private val contactPictures: Lazy<ContactPictureDao>,
    private val session: Lazy<SessionUsableCheck>,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : Fetcher.Factory<AvatarRef> {

    override fun create(data: AvatarRef, options: Options, imageLoader: ImageLoader): Fetcher? {
        if (options.diskCachePolicy != CachePolicy.DISABLED) return null
        return object : Fetcher {
            override suspend fun fetch(): FetchResult = withContext(ioDispatcher) { picture(data, options.fileSystem) }
        }
    }

    private suspend fun picture(ref: AvatarRef, fileSystem: FileSystem): SourceFetchResult {
        if (!session.get().checkSessionUsable()) throw AttachmentViewException(AttachmentViewException.Reason.SESSION_CLOSED)
        val conversationId = ref.conversationId
        val bytes = when {
            conversationId == null -> dao.get().own()
            ref.local -> contactPictures.get().of(conversationId)
            else -> dao.get().of(conversationId)
        } ?: throw AttachmentViewException(AttachmentViewException.Reason.MISSING)
        if (MediaSniffer.sniff(bytes) != SniffedType.JPEG) throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
        return SourceFetchResult(
            source = ImageSource(Buffer().write(bytes), fileSystem, AttachmentImageMetadata(DecodeKind.LINK_PREVIEW, ImageFormat.JPEG)),
            mimeType = ImageFormat.JPEG.mediaType,
            dataSource = DataSource.DISK,
        )
    }
}

/** The memory cache key of a profile picture: whose it is, the chat and the revision. */
internal object AvatarKeyer : Keyer<AvatarRef> {
    override fun key(data: AvatarRef, options: Options): String = "${if (data.local) "nyx-contact-picture" else "nyx-avatar"}:${data.conversationId ?: "own"}:${data.rev}"
}
