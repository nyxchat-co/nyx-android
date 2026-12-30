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

    /** The sender invited us and never took us in: the group is closed here. */
    NEVER_TAKEN_IN,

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
     * We do not know who created the group yet: the removal is kept, and applied once a roster
     * names its sender as the creator, or discarded once one names somebody else.
     */
    PENDING_CREATOR,

    /** The sender is not the group's creator as our own row records it, or left the group. */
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
