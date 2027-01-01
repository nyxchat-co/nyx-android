package com.nyx.nyxchat.domain.model

/**
 * Why a member's row in a group is a tombstone (`docs/protocols/groups.md`, "Leaving and removal").
 */
enum class GroupMemberLeftReason {
    /** The member sent `group-leave` from their own group DID. */
    LEFT,

    /** The group's creator removed the member with `group-remove` (E4.1b). */
    REMOVED,

    /** The member moved to a new group DID (`did-rebind`): the row keeps the old DID spoken for, so no roster brings it back. */
    MOVED,

    /**
     * Ours alone, on an ended membership and never on a member row: the member who invited us never took us in. It reads as a
     * removal in the chat and, unlike one, leaves anybody free to invite us again.
     */
    NOT_TAKEN_IN,
}

/**
 * What [com.nyx.nyxchat.domain.repository.GroupRepository.recordMemberLeft] did with a
 * `group-leave`. Only [LEFT] wrote anything.
 */
enum class GroupLeaveOutcome {
    /** The sender's row is now a tombstone, the participants and the roster queue follow. */
    LEFT,

    /** The sender had already left; nothing changed. */
    ALREADY_LEFT,

    /** We hold no member record of our own for the group. */
    NOT_OUR_GROUP,

    /** The sender is not a member of the group. */
    UNKNOWN_MEMBER,

    /** The sender DID is one of our own group DIDs. */
    OUR_OWN_DID,
}

/**
 * What [com.nyx.nyxchat.domain.repository.GroupRepository.recordMemberRemoved] did with a
 * `group-remove` (`docs/protocols/groups.md`, "Leaving and removal"). Only [REMOVED], [REMOVED_UNKNOWN], [REMOVED_US] and
 * [PENDING_CREATOR] wrote anything.
 */
enum class GroupRemoveOutcome {
    /** The named member's row is now a tombstone, the participants and the roster queue follow. */
    REMOVED,

    /**
     * The named DID was no member we knew yet: it now has a removal's tombstone, so a roster that
     * still lists it does not add it.
     */
    REMOVED_UNKNOWN,

    /** The frame named our own group DID: the group is closed on this device. */
    REMOVED_US,

    /** The named member had already left or been removed; nothing changed. */
    ALREADY_GONE,

    /** We hold no member record of our own for the group. */
    NOT_OUR_GROUP,

    /**
     * We do not know that the sender is the group's admin: we know of no admin yet, or a member who is not it sent the removal
     * and may be the next one. It is kept, and applied once our row names the sender.
     */
    PENDING_CREATOR,

    /** The sender is not the group's admin as our own row records it, and is not a member who could become it. */
    NOT_CREATOR,

    /** The frame named the creator, the one member a removal cannot name. */
    NAMES_CREATOR,

    /**
     * The named DID is no member of the group, and this device holds it elsewhere: one of our own
     * group DIDs, another group's member, another conversation's participant or the mediator.
     */
    DID_IN_USE,

    /** The sender DID is one of our own group DIDs. */
    OUR_OWN_DID,
}

/**
 * Who administers a group as this device knows it (`docs/protocols/groups.md`, "Handing the group over"), and what the
 * admin's screens need. All false and empty for a conversation that is no group we are in.
 *
 * @property isUs our own row records us as the admin
 * @property isGone the admin has left, naming nobody who is still here: the group has none. False while it is unknown who it is
 * @property successors the group DIDs of the current members who can take over from us, the longest standing first
 * @property unable the other current members, who cannot: their app has not said that it knows us as the admin
 * @property handedToUs an admin who left named us, so a member on an old version does not know that we are the admin
 * @property onMainDevice only the account's main device leaves a group it administers
 */
data class GroupAdmin(
    val isUs: Boolean = false,
    val isGone: Boolean = false,
    val successors: List<String> = emptyList(),
    val unable: List<String> = emptyList(),
    val handedToUs: Boolean = false,
    val onMainDevice: Boolean = true,
) {
    /** We are the admin and other members are in the group, so leaving it takes the admin away from them. */
    val leavesOthers: Boolean
        get() = isUs && (successors.isNotEmpty() || unable.isNotEmpty())

    // Fixed text only: the DIDs are what this app keeps out of logs
    override fun toString(): String = "GroupAdmin(isUs=$isUs, isGone=$isGone)"
}
