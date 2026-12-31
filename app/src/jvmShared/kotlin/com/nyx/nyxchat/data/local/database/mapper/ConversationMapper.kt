package com.nyx.nyxchat.data.local.database.mapper

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import com.nyx.nyxchat.data.local.database.entity.CallEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.model.ContactLocal
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationCall
import com.nyx.nyxchat.domain.model.ConversationReaction
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.utils.logging.Logger

/**
 * Mapper for converting between ConversationEntity and Conversation domain model.
 *
 * Handles JSON serialization/deserialization of participants list
 * and enum conversion between entity strings and domain enums.
 */
object ConversationMapper {

    private const val TAG = "ConversationMapper"

    private val gson = Gson()

    /**
     * Convert ConversationEntity to domain Conversation model.
     *
     * Note: lastMessage is not stored in the entity and should be fetched separately
     * via MessageDao queries for better performance.
     */
    fun toDomainModel(entity: ConversationEntity, lastMessage: Message? = null, local: ContactLocal? = null): Conversation {
        val participants = deserializeParticipants(entity.participants)

        return Conversation(
            id = entity.id,
            name = entity.displayName,
            participants = participants,
            lastMessage = lastMessage,
            unreadCount = entity.unreadCount,
            isPinned = entity.isPinned,
            mutedUntil = entity.mutedUntil,
            createdAt = entity.timestamp,
            updatedAt = entity.timestamp, // Using timestamp for both created and updated
            type = parseType(entity.type),
            status = parseStatus(entity.status),
            // Only whistles have a fetched avatar; it lives on the mediator origin and is stored
            // on the row. Direct and group avatars are generated locally and handled separately.
            avatarUrl = entity.logoUrl,
            orgId = entity.orgId,
            disappearSecs = entity.disappearSecs,
            disappearRev = entity.disappearRev,
            nameRev = entity.nameRev,
            avatarRev = entity.avatarRev,
            hasAvatar = entity.hasAvatar,
            shareAvatar = entity.shareAvatar,
            verifiedVia = entity.verifiedVia,
            verifiedAt = entity.verifiedAt,
            pairSecret = entity.pairSecret,
            isHidden = entity.isHidden,
            markedUnread = entity.markedUnread,
            unreadMention = entity.unreadMention,
            blocked = entity.blocked,
            isArchived = entity.isArchived,
            draftText = entity.draftText,
            draftReplyToId = entity.draftReplyToId,
            draftAt = entity.draftAt,
            nickname = local?.nickname,
            localPictureRev = local?.pictureRev,
        )
    }

    /**
     * Conversation type, falling back to DIRECT for a value this build does not know.
     *
     * A raw `valueOf` throws, and it throws inside the mapper that every conversation list goes
     * through - so one row written by a newer build (or corrupted) would empty the user's whole
     * chat list rather than degrade one entry. DIRECT is the safe default: it renders, and it
     * routes messages through the pairwise path the participants already describe.
     */
    private fun parseType(raw: String): ConversationType = runCatching { ConversationType.valueOf(raw) }
        .getOrElse {
            Logger.w(TAG, "Unknown conversation type in the database, defaulting to DIRECT")
            ConversationType.DIRECT
        }

    /**
     * Conversation status, falling back to ACTIVE for a value this build does not know.
     *
     * ACTIVE rather than PENDING or CLOSED: an unreadable status must not silently hide a
     * conversation from the list or disable sending in it.
     */
    private fun parseStatus(raw: String): ConversationStatus = runCatching { ConversationStatus.valueOf(raw) }
        .getOrElse {
            Logger.w(TAG, "Unknown conversation status in the database, defaulting to ACTIVE")
            ConversationStatus.ACTIVE
        }

    /**
     * Convert domain Conversation model to ConversationEntity.
     */
    fun toEntity(conversation: Conversation): ConversationEntity {
        val participantsJson = serializeParticipants(conversation.participants)

        return ConversationEntity(
            id = conversation.id,
            displayName = conversation.name,
            participants = participantsJson,
            unreadCount = conversation.unreadCount,
            isPinned = conversation.isPinned,
            mutedUntil = conversation.mutedUntil,
            timestamp = conversation.updatedAt,
            type = conversation.type.name,
            status = conversation.status.name,
            orgId = conversation.orgId,
            logoUrl = conversation.avatarUrl,
            disappearSecs = conversation.disappearSecs,
            disappearRev = conversation.disappearRev,
            nameRev = conversation.nameRev,
            avatarRev = conversation.avatarRev,
            hasAvatar = conversation.hasAvatar,
            shareAvatar = conversation.shareAvatar,
            verifiedVia = conversation.verifiedVia,
            verifiedAt = conversation.verifiedAt,
            pairSecret = conversation.pairSecret,
            isHidden = conversation.isHidden,
            markedUnread = conversation.markedUnread,
            unreadMention = conversation.unreadMention,
            blocked = conversation.blocked,
            isArchived = conversation.isArchived,
            draftText = conversation.draftText,
            draftReplyToId = conversation.draftReplyToId,
            draftAt = conversation.draftAt,
        )
    }

    /**
     * Whether [entity] really has [participantDid] as a participant.
     *
     * Deserializes and compares `userId` exactly. The SQL that finds candidates can only pattern
     * match the serialized JSON, which includes peer-supplied display names — so a substring hit
     * is not a participant match.
     */
    fun hasParticipant(entity: ConversationEntity, participantDid: String): Boolean = deserializeParticipants(entity.participants).any { it.userId == participantDid }

    /**
     * Whether [entity] holds [did]: as a participant, or as the DID its contact moved away from and may come back on
     * ([Participant.formerDid]). For the checks that a DID a peer chose is nobody's yet; routing asks [hasParticipant].
     */
    fun claimsDid(entity: ConversationEntity, did: String): Boolean = did in claimedIds(entity.participants)

    /** The DIDs a serialized participants column holds, as [claimsDid] counts them. */
    fun claimedIds(participantsJson: String): List<String> = deserializeParticipants(participantsJson).flatMap { listOfNotNull(it.userId, it.formerDid) }

    /**
     * The participant DIDs (`userId`) in a serialized participants column, read the same way
     * [hasParticipant] reads them.
     */
    fun participantIds(participantsJson: String): List<String> = deserializeParticipants(participantsJson).map { it.userId }

    /**
     * The DIDs a serialized participants column marks as ours (`isCurrentUser`), read the same way
     * as [participantIds]. Empty for a column that does not parse.
     */
    fun currentUserIds(participantsJson: String): List<String> = deserializeParticipants(participantsJson).filter { it.isCurrentUser }.map { it.userId }

    /**
     * The first candidate that genuinely has [participantDid] as a participant.
     */
    fun firstWithParticipant(entities: List<ConversationEntity>, participantDid: String): ConversationEntity? = entities.firstOrNull { hasParticipant(it, participantDid) }

    /**
     * Convert multiple entities to domain models.
     */
    fun toDomainModels(
        entities: List<ConversationEntity>,
        lastMessages: Map<String, Message> = emptyMap(),
        lastReactions: Map<String, ConversationReaction> = emptyMap(),
        locals: Map<String, ContactLocal> = emptyMap(),
        lastCalls: Map<String, ConversationCall> = emptyMap(),
    ): List<Conversation> = entities.map { entity ->
        toDomainModel(entity, lastMessages[entity.id], locals[entity.id]).copy(lastReaction = lastReactions[entity.id], lastCall = lastCalls[entity.id])
    }

    /** A call-log row as the list previews it, or null for a row written by a newer build with a value this one does not know. */
    fun callOf(row: CallEntity): ConversationCall? {
        val direction = CallDirection.entries.firstOrNull { it.name == row.direction } ?: return null
        val media = CallMedia.entries.firstOrNull { it.name == row.media } ?: return null
        val outcome = CallOutcome.entries.firstOrNull { it.name == row.outcome } ?: return null
        return ConversationCall(direction, media, outcome, row.createdAt)
    }

    /**
     * Convert multiple domain models to entities.
     */
    fun toEntities(conversations: List<Conversation>): List<ConversationEntity> = conversations.map { toEntity(it) }

    /**
     * Serialize participants list to JSON string.
     *
     * Public because the whistle accept rewrites just this column: the organisation participant's
     * DID is rebound from the public opener DID to the per-thread DID, and nothing else on the row
     * changes (`docs/protocols/whistles.md`, "Handshake messages").
     */
    fun serializeParticipants(participants: List<Participant>): String {
        val participantData = participants.map { participant ->
            ParticipantData(
                userId = participant.userId,
                displayName = participant.displayName,
                avatarUrl = participant.avatarUrl,
                role = participant.role.name,
                joinedAt = participant.joinedAt,
                isCurrentUser = participant.isCurrentUser,
                formerDid = participant.formerDid,
                formerUntil = participant.formerUntil,
            )
        }

        return gson.toJson(participantData)
    }

    /**
     * Deserialize JSON string to participants list.
     */
    internal fun deserializeParticipants(json: String): List<Participant> = try {
        val type = object : TypeToken<List<ParticipantData>>() {}.type
        val rows = JsonArray().apply { gson.fromJson(json, JsonArray::class.java).forEach { add(it.asJsonObject.withFieldNames()) } }
        val participantData = gson.fromJson<List<ParticipantData>>(rows, type)

        participantData.map { data ->
            Participant(
                userId = data.userId,
                displayName = data.displayName,
                avatarUrl = data.avatarUrl,
                role = ParticipantRole.valueOf(data.role),
                joinedAt = data.joinedAt,
                isCurrentUser = data.isCurrentUser,
                formerDid = data.formerDid,
                formerUntil = data.formerUntil,
            )
        }
    } catch (e: Exception) {
        emptyList()
    }

    /**
     * This participant under the names of [ParticipantData]. The release builds up to 1.0.2 wrote the letters
     * R8 gave the fields, in their order: `a` to `e` where it had dropped the avatar, `a` to `f` where it had not.
     * Such rows are on people's phones and in what a phone hands to its linked devices and backups.
     */
    private fun JsonObject.withFieldNames(): JsonObject {
        if (!has("a")) return this
        val names = if (has("f")) FIELD_NAMES else FIELD_NAMES - "avatarUrl"
        return JsonObject().also { named -> names.forEachIndexed { i, name -> named.add(name, get(('a' + i).toString())) } }
    }

    private val FIELD_NAMES = listOf("userId", "displayName", "avatarUrl", "role", "joinedAt", "isCurrentUser")

    /**
     * One participant as the column holds it. iOS and the desktop read the same text, so every name is
     * spelled out: without [SerializedName] R8 shortens it in a release build.
     */
    internal data class ParticipantData(
        @SerializedName("userId") val userId: String,
        @SerializedName("displayName") val displayName: String,
        @SerializedName("avatarUrl") val avatarUrl: String?,
        @SerializedName("role") val role: String,
        @SerializedName("joinedAt") val joinedAt: Long,
        @SerializedName("isCurrentUser") val isCurrentUser: Boolean,
        @SerializedName("formerDid") val formerDid: String? = null,
        @SerializedName("formerUntil") val formerUntil: Long? = null,
    )
}
