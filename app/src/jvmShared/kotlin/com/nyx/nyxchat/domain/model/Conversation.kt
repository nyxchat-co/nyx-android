package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome

/**
 * Domain model representing a conversation/chat in the application.
 *
 * A [ConversationType.NOTE_TO_SELF] conversation is the one chat that has no peer: an account has
 * at most one ([com.nyx.nyxchat.domain.repository.MessageRepository.getOrCreateNoteToSelf]), its
 * only participant is us, and its id is random like any local conversation's, so no peer can name it.
 */
data class Conversation(
    val id: String,
    val name: String?,
    val participants: List<Participant>,
    val lastMessage: Message?,
    val unreadCount: Int,
    val isPinned: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val type: ConversationType,
    val status: ConversationStatus,
    val avatarUrl: String?,
    /** Directory id of the organisation behind a [ConversationType.WHISTLE] conversation. */
    val orgId: String? = null,
    /** The disappearing-messages setting of the chat in seconds, 0 for off. */
    val disappearSecs: Int = 0,
    /** The revision of that setting, 0 until anyone sets it. */
    val disappearRev: Long = 0,
    /** The revision of the peer's name in a direct chat, or of the group's name; 0 until one arrives or is set. */
    val nameRev: Long = 0,
    /** The revision of the picture a peer or a group's creator set; 0 until one arrives or is set. */
    val avatarRev: Long = 0,
    /** Whether the chat holds a picture, shown in place of the letter avatar. */
    val hasAvatar: Boolean = false,
    /** Whether our own picture goes to the peer of this direct chat. */
    val shareAvatar: Boolean = true,
    /** How the contact was verified, or null while it is not; never shown as text. */
    val verifiedVia: String? = null,
    val verifiedAt: Long? = null,
    /** The secret the two ends of this direct chat share, in unpadded base64url; null for a chat without one. Never shown and never logged. */
    val pairSecret: String? = null,
    /** Left out of every list and count until the secret code reveals it; see [com.nyx.nyxchat.domain.hidden.HiddenCodeRepository]. */
    val isHidden: Boolean = false,
    /** The user marked it unread by hand, so the list shows a dot while it has no unread message. */
    val markedUnread: Boolean = false,
    /** An unread message mentions us; the list shows the mark only while [unreadCount] is above zero. */
    val unreadMention: Boolean = false,
    /** The user blocked this contact. */
    val blocked: Boolean = false,
    /** The text left in the composer and the message it replies to; the list previews it in place of the last message. */
    val draftText: String? = null,
    val draftReplyToId: String? = null,
    val draftAt: Long? = null,
    /** What the user calls the peer of a direct chat; shown instead of the name the peer chose. */
    val nickname: String? = null,
    /** The revision of the picture the user gave the peer of a direct chat; shown instead of the one the peer set. */
    val localPictureRev: Long? = null,
    /** What the user calls the members of a group who are contacts, by group DID; shown instead of their names in the group, never sent. */
    val memberNicknames: Map<String, String> = emptyMap(),
    /** The newest reaction in the chat, only while it is newer than [lastMessage]; the list previews it instead. */
    val lastReaction: ConversationReaction? = null,
    /** The newest call of a direct chat, only while it is newer than [lastMessage]; the list previews it instead. */
    val lastCall: ConversationCall? = null,
    /** When the mute ends in epoch milliseconds: null while not muted, [MUTED_ALWAYS] until the person unmutes. */
    val mutedUntil: Long? = null,
    /** Moved out of the main list into the archive; it keeps notifying unless it is muted. */
    val isArchived: Boolean = false,
) {
    /** Whether the mute still holds at [now]. A mute that has run out is no mute: nothing is written when it ends. */
    fun isMutedAt(now: Long): Boolean = mutedUntil?.let { it > now } == true

    val isMuted: Boolean
        get() = isMutedAt(System.currentTimeMillis())

    /** The Coil model of the picture shown for this chat: a direct chat's contact, or the one a group's creator set; null when there is none. */
    val avatarRef: AvatarRef?
        get() = when (type) {
            ConversationType.DIRECT -> AvatarRef.ofContact(id, localPictureRev, hasAvatar, avatarRev)
            ConversationType.GROUP -> if (hasAvatar) AvatarRef(id, avatarRev) else null
            ConversationType.WHISTLE, ConversationType.NOTE_TO_SELF -> null
        }

    // Names, DIDs and the draft are the user's words
    override fun toString(): String = "Conversation(type=$type, status=$status)"

    /**
     * Get display name for the conversation
     */
    val displayName: String
        get() =
            when (type) {
                ConversationType.DIRECT -> {
                    // For direct chats, show the other participant's name
                    peerName ?: "Unknown"
                }
                ConversationType.GROUP -> {
                    // For groups, use the group name or participant names
                    name ?: participants
                        .filter { !it.isCurrentUser }
                        .take(3)
                        .joinToString(", ") { memberNicknames[it.userId] ?: it.displayName }
                }
                ConversationType.WHISTLE -> {
                    // For whistles, show the company/organization name
                    name ?: participants.firstOrNull { !it.isCurrentUser }?.displayName ?: "Unknown"
                }
                // Has no name of its own: screens show their localized "Note to self" title
                ConversationType.NOTE_TO_SELF -> name.orEmpty()
            }

    /** The name the user sees for the other person of a direct chat: the nickname, else the name they chose. */
    val peerName: String?
        get() = nickname ?: getOtherParticipant()?.displayName

    /** What the user calls [did] in this chat: the peer of a direct chat or a member of a group; null for us and for anybody without a nickname. */
    fun nicknameOf(did: String): String? = memberNicknames[did] ?: nickname?.takeIf { participants.any { it.userId == did && !it.isCurrentUser } }

    /** Whether this is the account's note-to-self conversation: local only, nothing in it is ever sent. */
    val isNoteToSelf: Boolean
        get() = type == ConversationType.NOTE_TO_SELF

    /** Whether the list row shows the `@`: an unread message mentions us and some message is still unread. */
    val showsMentionMark: Boolean
        get() = unreadMention && unreadCount > 0

    /**
     * Check if conversation has unread messages, or was marked unread by hand
     */
    val hasUnreadMessages: Boolean
        get() = unreadCount > 0 || markedUnread

    /** When the list last had something to show for this chat: [updatedAt], or the call that came after it. */
    val lastActivityAt: Long
        get() = maxOf(updatedAt, lastCall?.at ?: 0L)

    /**
     * Get the other participant in a direct conversation
     */
    fun getOtherParticipant(): Participant? = if (type == ConversationType.DIRECT) {
        participants.firstOrNull { !it.isCurrentUser }
    } else {
        null
    }

    /**
     * Where the scanner's side of a connection stands as of [now], or null for any other
     * conversation: a DIRECT conversation that is still PENDING is waiting for the inviter's
     * INVITE-ACCEPT.
     *
     * [PendingConnectionState.EXPIRED] once [com.nyx.nyxchat.constants.AppConstants.Invite.PENDING_REQUEST_TTL_MS]
     * has passed since the row was created: the inviter can accept no INVITE that old, so no accept
     * is expected any more. The state is only a label. An accept that does arrive late still turns
     * the row ACTIVE, because the accept handler has no age check on purpose
     * (`ProcessInviteAcceptUseCase`), and the row leaves this state with it.
     */
    fun pendingConnectionState(now: Long): PendingConnectionState? = if (type == ConversationType.DIRECT && status == ConversationStatus.PENDING) {
        if (now - createdAt > com.nyx.nyxchat.constants.AppConstants.Invite.PENDING_REQUEST_TTL_MS) PendingConnectionState.EXPIRED else PendingConnectionState.WAITING
    } else {
        null
    }

    companion object {
        /** The [mutedUntil] of a mute with no end. */
        const val MUTED_ALWAYS = Long.MAX_VALUE

        /** The id of the stand-in row the chat list pins before the note-to-self conversation exists. Not a stored id. */
        const val NOTE_TO_SELF_STAND_IN_ID = ""

        /**
         * The `userId` of our participant in the note-to-self conversation. Not a DID: nothing is
         * packed or addressed in that conversation, so no DID is ever made for it, and no mediator
         * hears of it.
         */
        const val NOTE_TO_SELF_USER_ID = "note-to-self-me"

        /**
         * The chat id a `sync` item names the note-to-self conversation by. Each device made its own row under its own id, so the
         * item names the conversation by this and the receiving device files it in its own note.
         */
        const val NOTE_TO_SELF_SYNC_ID = "note-to-self"

        /**
         * A note-to-self conversation under [id]: an empty ACTIVE row at [updatedAt]. The stored
         * one is made on the first open; until then the chat list pins one under
         * [NOTE_TO_SELF_STAND_IN_ID].
         */
        fun noteToSelf(id: String = NOTE_TO_SELF_STAND_IN_ID, updatedAt: Long = 0L): Conversation = Conversation(
            id = id,
            name = null,
            participants = listOf(
                Participant(
                    userId = NOTE_TO_SELF_USER_ID,
                    displayName = "",
                    avatarUrl = null,
                    role = ParticipantRole.OWNER,
                    joinedAt = updatedAt,
                    isCurrentUser = true,
                ),
            ),
            lastMessage = null,
            unreadCount = 0,
            isPinned = true,
            createdAt = updatedAt,
            updatedAt = updatedAt,
            type = ConversationType.NOTE_TO_SELF,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        )
    }
}

/**
 * The state of a connection this device asked for and the other person has not accepted:
 * [Conversation.pendingConnectionState].
 */
enum class PendingConnectionState {
    /** The other person can still accept. */
    WAITING,

    /** The other person can no longer accept. */
    EXPIRED,
}

/**
 * Status of conversation
 */
enum class ConversationStatus {
    PENDING, // Invitation sent but not yet accepted
    ACTIVE, // Conversation is active and visible
    CLOSED, // Whistle closed by either side: history stays readable, sending is disabled
}

/** A reaction [reactorDid] set in a conversation at [at]; [emoji] is never shown to anyone but the person holding the phone. */
data class ConversationReaction(val reactorDid: String, val emoji: String, val at: Long) {
    // The emoji and the DID name what the chat is about
    override fun toString(): String = "ConversationReaction"

    /** This reaction when it is newer than [lastMessage], and null once a newer message exists. */
    fun ifNewerThan(lastMessage: Message?): ConversationReaction? = takeIf { lastMessage != null && at > lastMessage.timestamp }
}

private val MISSED_OUTCOMES = setOf(CallOutcome.MISSED, CallOutcome.DECLINED, CallOutcome.CANCELLED, CallOutcome.FAILED)

/** The newest call of a conversation, as the chat list previews it. [at] is the time the call log shows. */
data class ConversationCall(val direction: CallDirection, val media: CallMedia, val outcome: CallOutcome, val at: Long) {
    /** Whether the row says "Missed call": an incoming call we did not answer. */
    val isMissed: Boolean get() = direction == CallDirection.INCOMING && outcome in MISSED_OUTCOMES

    /** This call when it is newer than [lastMessage] and [lastReaction] (or there are none), else null. */
    fun ifNewerThan(lastMessage: Message?, lastReaction: ConversationReaction?): ConversationCall? = takeIf { at > maxOf(lastMessage?.timestamp ?: Long.MIN_VALUE, lastReaction?.at ?: Long.MIN_VALUE) }
}

/**
 * Participant in a conversation
 */
data class Participant(
    val userId: String,
    val displayName: String,
    val avatarUrl: String?,
    val role: ParticipantRole,
    val joinedAt: Long,
    val isCurrentUser: Boolean,
    /**
     * The DID the contact of a direct chat had before its last move (`did-rebind`), and when it moved (epoch ms). Its
     * device may be restored from a backup older than the move, and then speaks as this DID again.
     */
    val formerDid: String? = null,
    val formerUntil: Long? = null,
)

/**
 * Role of a participant in a conversation
 */
enum class ParticipantRole {
    OWNER,
    ADMIN,
    MEMBER,
}

/** A live one-to-one chat: the only kind a contact can be blocked in or called from. */
fun Conversation.isLiveDirect(): Boolean = type == ConversationType.DIRECT && status == ConversationStatus.ACTIVE

/** A live one-to-one chat we have not blocked. */
fun Conversation.canBeCalled(): Boolean = isLiveDirect() && !blocked
