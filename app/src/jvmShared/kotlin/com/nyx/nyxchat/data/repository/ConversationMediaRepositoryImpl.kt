package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.ConversationItemRow
import com.nyx.nyxchat.data.local.database.dao.LinkMessageRow
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.AttachmentSummary
import com.nyx.nyxchat.data.local.database.mapper.AttachmentMapper
import com.nyx.nyxchat.domain.attachment.model.ConversationMediaItem
import com.nyx.nyxchat.domain.attachment.model.ConversationMediaPage
import com.nyx.nyxchat.domain.attachment.model.LinkMessage
import com.nyx.nyxchat.domain.attachment.repository.ConversationMediaRepository
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import com.nyx.nyxchat.domain.model.MessageStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The media screen's lists ([ConversationMediaRepository]) over the DAO's three queries. Each reads
 * one row more than the window asks for: that row tells whether older ones exist, without a count,
 * and is not handed on. A link preview is read from the JSON the message row keeps and never fetched.
 */
@Singleton
class ConversationMediaRepositoryImpl @Inject constructor(
    private val attachmentDao: AttachmentDao,
) : ConversationMediaRepository {

    override fun observeMedia(conversationId: String, now: Long, limit: Int): Flow<ConversationMediaPage<ConversationMediaItem>> = attachmentDao.observeMediaItems(conversationId, now, limit + 1).endOnLock().map { rows -> rows.page(limit) { it.toDomain() } }

    override fun observeFiles(conversationId: String, now: Long, limit: Int): Flow<ConversationMediaPage<ConversationMediaItem>> = attachmentDao.observeFileItems(conversationId, now, limit + 1).endOnLock().map { rows -> rows.page(limit) { it.toDomain() } }

    override fun observeLinkMessages(conversationId: String, now: Long, limit: Int): Flow<ConversationMediaPage<LinkMessage>> = attachmentDao.observeLinkMessages(conversationId, now, limit + 1).endOnLock().map { rows -> rows.page(limit) { it.toDomain() } }

    private inline fun <R, T> List<R>.page(limit: Int, transform: (R) -> T): ConversationMediaPage<T> = ConversationMediaPage(take(limit).map(transform), hasMore = size > limit)

    private fun ConversationItemRow.toDomain() = ConversationMediaItem(
        attachment = AttachmentMapper.toDomainModel(
            AttachmentSummary(
                id = id,
                messageId = messageId,
                itemIndex = itemIndex,
                kind = kind,
                mediaType = mediaType,
                sniffedType = sniffedType,
                filename = filename,
                size = size,
                width = width,
                height = height,
                durationMs = durationMs,
                transferState = transferState,
                transferredBytes = transferredBytes,
                peerFetchState = peerFetchState,
            ),
        ),
        messageId = messageId,
        senderId = senderId,
        messageStatus = MessageStatus.valueOf(messageStatus),
        timestamp = timestamp,
        expiresAt = expiresAt,
    )

    private fun LinkMessageRow.toDomain() = LinkMessage(
        messageId = id,
        content = content,
        timestamp = timestamp,
        expiresAt = expiresAt,
        preview = LinkPreviewCodec.decodeStored(linkPreview),
    )
}
