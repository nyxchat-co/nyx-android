package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.PeerFeaturesCodec
import com.nyx.nyxchat.data.attachments.PeerFeaturesParseResult
import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.WhistleFeaturesDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.WhistleFeaturesEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
import com.nyx.nyxchat.domain.attachment.model.PeerFeatures
import com.nyx.nyxchat.domain.attachment.repository.WhistleAttachmentsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [WhistleAttachmentsRepository] over Room: `whistle_features`, and the attachment rows for
 * [hasSentImage].
 *
 * An accept's `features` and `attachments` members are read by [PeerFeaturesCodec], the rules of
 * the attachments protocol; the record keeps what they say, not their text. The accept's other
 * members are none of the codec's business.
 */
@Singleton
class WhistleAttachmentsRepositoryImpl @Inject constructor(
    private val whistleFeaturesDao: WhistleFeaturesDao,
    private val attachmentDao: AttachmentDao,
    private val conversationDao: ConversationDao,
    private val codec: PeerFeaturesCodec,
) : WhistleAttachmentsRepository {

    override fun observeSupport(conversationId: String): Flow<PeerAttachmentSupport> = whistleFeaturesDao.observe(conversationId)
        .endOnLock()
        .map { row -> row?.let(::supportOf) ?: PeerAttachmentSupport.Unknown }
        .distinctUntilChanged()

    override suspend fun support(conversationId: String): PeerAttachmentSupport = whistleFeaturesDao.get(conversationId)?.let(::supportOf) ?: PeerAttachmentSupport.Unknown

    override suspend fun storeFromAccept(conversationId: String, acceptBody: JSONObject) {
        val features = (codec.parse(acceptBody) as? PeerFeaturesParseResult.Valid)?.features ?: PeerFeatures(emptySet())
        whistleFeaturesDao.upsert(rowOf(conversationId, features))
    }

    override suspend fun hasSentImage(conversationId: String): Boolean {
        val conversation = conversationDao.getConversationById(conversationId)?.let { ConversationMapper.toDomainModel(it) } ?: return false
        val ourDid = conversation.participants.firstOrNull { it.isCurrentUser }?.userId?.takeIf { it.isNotBlank() } ?: return false
        return attachmentDao.hasItemOfKindFrom(conversationId, ourDid, AttachmentKind.IMAGE.name)
    }

    private fun rowOf(conversationId: String, features: PeerFeatures): WhistleFeaturesEntity {
        val attachments = features.attachments
        return WhistleFeaturesEntity(
            conversationId = conversationId,
            supportsAttachments = attachments != null,
            receive = attachments?.receive.orEmpty().sorted().joinToString(KIND_SEPARATOR) { it.name },
            maxBytes = attachments?.maxBytes ?: 0,
        )
    }

    private fun supportOf(row: WhistleFeaturesEntity): PeerAttachmentSupport = if (!row.supportsAttachments) {
        PeerAttachmentSupport.Unsupported
    } else {
        PeerAttachmentSupport.Supported(
            receive = row.receive.split(KIND_SEPARATOR).mapNotNull { name -> AttachmentKind.entries.firstOrNull { it.name == name } }.toSet(),
            maxBytes = row.maxBytes,
        )
    }

    private companion object {
        const val KIND_SEPARATOR = ","
    }
}
