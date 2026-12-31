package com.nyx.nyxchat.domain.model

/**
 * Represents a pending group invite sent to a contact.
 * Tracks the nonce for validation when the invite is accepted.
 */
data class GroupInvite(
    val id: String,
    val groupId: String,
    val inviteeContactId: String, // The contact we invited (their pairwise DID with us)
    val inviterGroupDid: String, // Our group DID that we shared in the invite
    val nonce: String, // Unique nonce for validating accept
    val contactName: String, // Name we know them by
    val createdAt: Long,
    val status: GroupInviteStatus,
)

enum class GroupInviteStatus {
    PENDING,

    /** Ours, stored and waiting for its turn to be sent. */
    QUEUED, // Invite sent, waiting for accept
    ACCEPTED, // Invite accepted
    REJECTED, // Invite rejected/ignored
    EXPIRED, // Invite expired
    CANCELLED, // We left the group before the invitee answered; an accept is owed our group-leave
    REVIVED, // Incoming only: an ignored invite its inviter sent again, waiting for the user a second time
    IGNORED, // Incoming only: a revived invite the user ignored again; a further resend is dropped
}

/**
 * What [com.nyx.nyxchat.domain.repository.GroupRepository.markInviteAccepted] recorded for an
 * accept of one of our invites.
 */
enum class GroupInviteAcceptOutcome {
    /** A new member joined, and the roster is queued for every other member. */
    JOINED,

    /**
     * The accepter's group DID was already in the group (`docs/protocols/groups.md`, "Creating and joining"): only the invite
     * changed, and nobody is owed a roster.
     */
    ALREADY_MEMBER,
}

/**
 * Where the contacts this device ties to a group stand for an invite to it, as the add-members
 * picker shows them (`docs/protocols/groups.md`). Each set holds the pairwise DIDs of our
 * one-to-one chats, and no DID is in more than one of them; a contact in none can be invited.
 *
 * A contact is tied to a group DID by the accept of an invite of ours that names them, or by their
 * own invite to us.
 *
 * @property memberPairwiseDids contacts with a group DID that is a current member of the group:
 *   "Already in the group"
 * @property invitedPairwiseDids contacts with an invite of ours to the group still PENDING or QUEUED:
 *   "Already invited"
 * @property removedPairwiseDids contacts whose membership the group's creator ended by a removal,
 *   whom only the creator may invite back; always empty on the creator's own device
 */
data class GroupInviteStanding(
    val memberPairwiseDids: Set<String> = emptySet(),
    val invitedPairwiseDids: Set<String> = emptySet(),
    val removedPairwiseDids: Set<String> = emptySet(),
) {
    // Counts only: every element is a contact's pairwise DID
    override fun toString(): String = "GroupInviteStanding(members=${memberPairwiseDids.size}, " +
        "invited=${invitedPairwiseDids.size}, removed=${removedPairwiseDids.size})"
}

/**
 * Represents an incoming group invite received from a contact.
 *
 * @property id Local row id — the handle [com.nyx.nyxchat.domain.group.usecase.AcceptGroupInviteUseCase]
 *   and [com.nyx.nyxchat.domain.group.usecase.RejectGroupInviteUseCase] take. Defaults to an empty
 *   string so UI previews can build an invite without one.
 * @property groupName Name the inviter gave the group, carried in the invite body. Blank when the
 *   peer omitted it.
 * @property inviterName Name we know the inviter by. Resolved from the DIRECT conversation we share
 *   with [inviterPairwiseDid], falling back to the name carried in the invite body.
 * @property inviteePairwiseDid The pairwise DID the inviter addressed the invite to, from the body's
 *   `invitee`. Null when the inviter's client sends none. Only the invite as it arrives carries it:
 *   it is not stored, so an invite read back from the database has none.
 * @property adminDid The group DID of the group's creator, from the body's `admin_did`
 *   (`docs/protocols/groups.md`, "Leaving and removal"). Null when the inviter's client sends none, or the inviter does not
 *   know it. Stored with the invite, and recorded as the group's creator when it is accepted.
 * @property timer The invite body's `timer`, read as a content message's is
 *   ([com.nyx.nyxchat.domain.control.ChatTimerCodec.ofInvite]); stored with the invite.
 */
data class IncomingGroupInvite(
    val groupId: String,
    val inviterGroupDid: String, // Inviter's group DID
    val inviterPairwiseDid: String, // Inviter's pairwise DID (from existing chat)
    val inviterName: String, // Name we know them by
    val nonce: String,
    val receivedAt: Long,
    val id: String = "",
    val groupName: String = "",
    val inviteePairwiseDid: String? = null,
    val adminDid: String? = null,
    /** The inviter's `rk`: the keys the Olm session to [inviterGroupDid] starts from. */
    val bundle: PeerBundle? = null,
    /** The group's disappearing-messages setting when we were invited, from the body's `timer`; null when it carried none. */
    val timer: com.nyx.nyxchat.domain.control.ChatTimer? = null,
    /** What the user calls the inviter. Shown in place of [inviterName] on this phone; accepting stores [inviterName] as the member's name. */
    val inviterNickname: String? = null,
) {
    /** The name the user sees for the inviter. */
    val shownInviterName: String get() = inviterNickname ?: inviterName

    // Fixed text only: every field but the time is a DID, a name, an id or the nonce
    override fun toString(): String = "IncomingGroupInvite(receivedAt=$receivedAt)"
}

/**
 * Represents a group member as received in group-members message.
 *
 * @property isAdmin the roster entry is marked `"admin": true`: the member who created the group
 *   (`docs/protocols/groups.md`, "Leaving and removal"). Only a roster carries it; a member read from the database has false.
 */
data class GroupMember(
    val name: String,
    val groupDid: String,
    val isAdmin: Boolean = false,
    /** The picture of the contact this member is known to be, or null: the device holds no other link. */
    val picture: AvatarRef? = null,
    /** The id of the direct chat with the contact this member is known to be, or null. */
    val chatId: String? = null,
    /** What the user calls the contact this member is known to be. Shown in place of [name] on this phone, and never sent. */
    val nickname: String? = null,
    /** The first DID this member had in the group, before any move: [groupDid] for one who never moved. */
    val firstDid: String = groupDid,
) {
    /** What colours this member's avatar: the direct chat when there is one, so a person looks the same everywhere, else the first group DID, so a move does not recolour them. */
    val avatarSeed: String get() = chatId ?: firstDid

    /** The name the user sees for this member; [name] is the one the group knows. */
    val shownName: String get() = nickname ?: name

    // Fixed text only: the name and the DID are what this app keeps out of logs
    override fun toString(): String = "GroupMember(isAdmin=$isAdmin)"
}
