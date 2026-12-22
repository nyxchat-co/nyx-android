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
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.model.LinkPreviewImageRef
import dagger.Lazy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coil's fetcher factory for [LinkPreviewImageRef]: the thumbnail of a message's link preview, read
 * from its row and handed to the isolated decoder as [DecodeKind.LINK_PREVIEW].
 *
 * The bytes came from the sender, or from a page the sender's phone loaded, so they are untrusted
 * either way. Only a JPEG is passed on (the sniff runs here, and the isolated decoder refuses
 * anything else for this kind again); nothing here decodes a pixel. The result carries
 * [AttachmentImageMetadata], which only [IsolatedImageDecoderDecoder] decodes.
 *
 * As for attachment images, a request that would allow Coil's disk cache gets no fetcher
 * (`AttachmentRequestInterceptor` turns it off), and the session is checked before the row is read.
 * The DAO is reached through [Lazy], so building this builds no database before the PIN.
 */
@Singleton
class LinkPreviewThumbFetcher @Inject constructor(
    private val dao: Lazy<MessageDao>,
    private val session: Lazy<SessionUsableCheck>,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : Fetcher.Factory<LinkPreviewImageRef> {

    override fun create(data: LinkPreviewImageRef, options: Options, imageLoader: ImageLoader): Fetcher? {
        if (options.diskCachePolicy != CachePolicy.DISABLED) return null
        return object : Fetcher {
            override suspend fun fetch(): FetchResult = withContext(ioDispatcher) { thumb(data.messageId, options.fileSystem) }
        }
    }

    private suspend fun thumb(messageId: String, fileSystem: FileSystem): SourceFetchResult {
        if (!session.get().checkSessionUsable()) throw AttachmentViewException(AttachmentViewException.Reason.SESSION_CLOSED)
        val bytes = dao.get().thumbOf(messageId) ?: throw AttachmentViewException(AttachmentViewException.Reason.MISSING)
        if (MediaSniffer.sniff(bytes) != SniffedType.JPEG) throw AttachmentViewException(AttachmentViewException.Reason.TYPE_MISMATCH)
        return SourceFetchResult(
            source = ImageSource(Buffer().write(bytes), fileSystem, AttachmentImageMetadata(DecodeKind.LINK_PREVIEW, ImageFormat.JPEG)),
            mimeType = ImageFormat.JPEG.mediaType,
            dataSource = DataSource.DISK,
        )
    }
}

/** The memory cache key of a link preview thumbnail: the message id alone. */
internal object LinkPreviewImageKeyer : Keyer<LinkPreviewImageRef> {
    override fun key(data: LinkPreviewImageRef, options: Options): String = "nyx-link-preview:${data.messageId}"
}
