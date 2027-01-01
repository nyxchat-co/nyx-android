package com.nyx.nyxchat.domain.group

/**
 * A group operation that failed for a known reason. Callers log a failure by its type only
 * (`javaClass.simpleName`), so each reason is its own class, named for what happened. The
 * message is fixed text and carries no DID, id, name or Navia text; [InvitePackFailed] and
 * [AcceptPackFailed] add only the type of the Navia error.
 */
sealed class GroupFailure(message: String) : IllegalStateException(message) {
    /** We hold no member record of our own for the group. */
    class NotGroupMember : GroupFailure("Not a member of this group")

    /** The roster's sender is not a current member of the group. */
    class SenderNotGroupMember : GroupFailure("Sender is not a member of this group")

    /** The group is not an active group of ours, so there is nothing to leave. */
    class NotActiveGroup : GroupFailure("Not an active group of ours")

    /** The DID is not a current member of an active group we created. */
    class MemberNotRemovable : GroupFailure("Not a member we can remove")

    /** There is no chat with the contact to send the invite over. */
    class NoDirectChat : GroupFailure("No existing chat with this contact")

    /** The group's creator removed this member, and only the creator may invite them back. */
    class RejoinRefused : GroupFailure("Only the group's creator can invite back a member they removed")

    /** This is a linked device and the main device did not do what it was asked: it is away or refused. */
    class MainDeviceAway : GroupFailure("The main device did not answer")

    /** This is a linked device and the app on the main device is too old to do what it was asked. */
    class MainDeviceOutdated : GroupFailure("The main device does not know this request")

    /** This is a linked device at Maximum, where only the main device invites into a group: asking it would tie the account's devices to the contact. */
    class InviteOnMainDevice : GroupFailure("Only the main device invites at this level")

    /** This is a linked device at Maximum: a group is made and an invite to one accepted on the main device only, for the reason an invite is sent there only. */
    class MainDeviceOnly : GroupFailure("Only the main device does this at this level")

    /** This is a linked device and its clock and the main device's are too far apart to tell a new request from an old one. */
    class DeviceClocksDiffer : GroupFailure("The clocks of the two devices differ")

    /** This is a linked device and the main device did it: the group reaches this device by sync, so there is no result to hand back. */
    class DoneOnMainDevice : GroupFailure("Done on the main device")

    /** This is a linked device of the account that administers the group: only the main device hands it on, so only it leaves. */
    class AdminOnMainDevice : GroupFailure("Only the main device leaves a group it administers")

    /** The member named to take over cannot: they left, never said that they know us as the admin, or we are not it. */
    class SuccessorUnavailable : GroupFailure("The member cannot take the group over")

    /** The group has [com.nyx.nyxchat.constants.AppConstants.Group.MAX_MEMBERS] members already. */
    class GroupFull : GroupFailure("The group is full")

    /** No invite matches. */
    class InviteNotFound : GroupFailure("Invite not found")

    /** The invite was already settled. */
    class InviteNotPending : GroupFailure("Invite is no longer pending")

    /** The invite was cancelled when we left the group. */
    class InviteCancelledByLeave : GroupFailure("Invite was cancelled when we left the group")

    /** The accepter's group DID is already in use on this device. */
    class AccepterDidInUse : GroupFailure("Accepter group DID is already in use")

    /** The inviter's group DID is already in use on this device. */
    class InviterDidInUse : GroupFailure("Inviter group DID is already in use")

    /** The invite's ratchet bundle is missing or the engine refused it: the invite cannot be accepted, now or on any retry. */
    class InviteBundleRefused : GroupFailure("The invite's ratchet bundle was refused")

    /** Registering the group DID with the mediator failed without an error of its own. */
    class AuthFailed : GroupFailure("Failed to authenticate group DID")

    /** The socket is not connected. */
    class SocketNotConnected : GroupFailure("WebSocket not connected")

    /** The contact is a member of the group already, so there is nothing to send. */
    class AlreadyMember : GroupFailure("The contact is already a member of this group")

    /** The same invite went to this contact less than a minute ago. */
    class ResendTooSoon : GroupFailure("The invite was sent again too soon")

    /** The socket refused the group invite. */
    class SocketRefused : GroupFailure("WebSocket refused the group invite")

    /** Navia could not pack the invite; [errorType] is the Navia error's type, never its text. */
    class InvitePackFailed(val errorType: String) : GroupFailure("Failed to send invite: $errorType")

    /** Navia could not pack the accept; [errorType] is the Navia error's type, never its text. */
    class AcceptPackFailed(val errorType: String) : GroupFailure("Failed to send accept: $errorType")

    /** A result in a state the call never returns, such as loading. */
    class UnexpectedResult : GroupFailure("Unexpected result")
}
