package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.domain.model.AvatarRef

enum class GroupCallPhase { IDLE, JOINING, ACTIVE, RECONNECTING, ENDED }

/** One participant the screen shows: a member of the group whose key this device has opened. */
data class GroupCallParticipant(
    /** The pseudonym in the room; the key of its picture. */
    val pid: String,
    val memberDid: String,
    val name: String,
    val avatar: AvatarRef?,
    val muted: Boolean,
    val camera: Boolean,
    val speaking: Boolean,
    val proven: Boolean,
    /** Colours the avatar: the direct chat with this member when there is one, else their group DID. */
    val seed: String = memberDid,
    /** The member is in the call on another device as well, shown before this one. */
    val otherDevice: Boolean = false,
) {
    // The DID and the name name a person
    override fun toString(): String = "GroupCallParticipant(muted=$muted, camera=$camera, speaking=$speaking, proven=$proven)"
}

/** A member who has not answered this linked device: an app from before linked devices drops what it sends. */
data class GroupCallOutdated(val memberDid: String, val name: String) {
    override fun toString(): String = "GroupCallOutdated"
}

/** What the person changes about their own side of the call. */
data class GroupCallControls(
    val muted: Boolean = true,
    val cameraOn: Boolean = false,
    val frontCamera: Boolean = true,
    val route: CallRoute? = null,
    val routes: Set<CallRoute> = emptySet(),
    /** This device publishes its screen. */
    val sharingScreen: Boolean = false,
)

/**
 * What the group call screen, the chat's strip and the call service read.
 *
 * @property participants the other members of the call whose key opened, speakers first
 * @property connectedAtElapsedMs when the media connected first, on the monotonic clock; null before
 * @property video whether the call was started with video, so the screen opens on a camera
 * @property needsUpdate on a linked device, a member who has to update the app before the two can hear each other; null when none
 * @property screenSharer the pseudonym of the participant whose screen is shown large; null when none shares. At most one does: a new sharer replaces the old
 */
data class GroupCallState(
    val phase: GroupCallPhase = GroupCallPhase.IDLE,
    val callId: String? = null,
    val groupId: String? = null,
    val participants: List<GroupCallParticipant> = emptyList(),
    val self: GroupCallControls = GroupCallControls(),
    val failure: GroupCallFailure? = null,
    val video: Boolean = false,
    val connectedAtElapsedMs: Long? = null,
    val screenSharer: String? = null,
    val needsUpdate: GroupCallOutdated? = null,
) {
    /** The call holds the device: a second call cannot start and the session stays open. */
    val isEngaged: Boolean get() = phase == GroupCallPhase.JOINING || phase == GroupCallPhase.ACTIVE || phase == GroupCallPhase.RECONNECTING

    /** Someone's camera is on, ours included, or a screen is shared. */
    val showsVideo: Boolean get() = isEngaged && (self.cameraOn || screenSharer != null || participants.any { it.camera })
}

/** What happens to a group call. */
sealed interface GroupCallEvent {
    /** The person starts [start] in a group where [ourDid] is our DID; [roster] maps each member's DID to what the screen shows. It may take the place of the call [replaces]. */
    data class Start(val start: GroupCallStart, val ourDid: String, val roster: Map<String, RosterEntry>, val replaces: String? = null) : GroupCallEvent {
        // The DIDs name a person
        override fun toString(): String = "Start"
    }

    /** The person joins [call], as [GroupCallJoin] says. It may take the place of the call [replaces]. */
    data class Join(val call: GroupCall, val ourDid: String, val roster: Map<String, RosterEntry>, val origin: GroupCallOrigin, val video: Boolean = false, val replaces: String? = null) : GroupCallEvent {
        override fun toString(): String = "Join"
    }

    /** The start of [callId] reached no member and cannot: this linked device is not one they know yet. */
    data class NotAnnounced(val callId: String) : GroupCallEvent

    /** Nothing took the place of the call [callId]. */
    data class NotReplaced(val callId: String) : GroupCallEvent

    data class Opened(val token: Int) : GroupCallEvent

    data class OpenFailed(val token: Int, val failure: GroupCallFailure) : GroupCallEvent

    data class Granted(val token: Int) : GroupCallEvent

    data class JoinFailed(val token: Int, val failure: GroupCallFailure) : GroupCallEvent

    data object MediaConnected : GroupCallEvent

    data object MediaReconnecting : GroupCallEvent

    data object MediaReconnected : GroupCallEvent

    /** The SDK gave the room up, or the relay guard failed ([failure] [GroupCallFailure.MEDIA]). */
    data class MediaDropped(val failure: GroupCallFailure) : GroupCallEvent

    data class RemoteJoined(val pid: String) : GroupCallEvent

    /** Someone whose pseudonym belongs to no one on the roster is in the room: not shown, but the room is not empty. */
    data class StrangerJoined(val pid: String) : GroupCallEvent

    data class RemoteLeft(val pid: String) : GroupCallEvent

    /** Another device of our own account is in the room: not shown and never keyed, but the room is not empty. */
    data class OwnJoined(val pid: String) : GroupCallEvent

    data class RemoteState(val pid: String, val muted: Boolean? = null, val camera: Boolean? = null) : GroupCallEvent

    data class Speakers(val pids: Set<String>) : GroupCallEvent

    data class RemoteScreen(val pid: String, val sharing: Boolean) : GroupCallEvent

    /** Share the screen or window [sourceId], or stop sharing for null. */
    data class SetScreenShare(val sourceId: String?) : GroupCallEvent

    /** The shared screen ended without the person asking. */
    data object ScreenShareEnded : GroupCallEvent

    /** A key of [pid] opened in the session with [seatDid], a seat of the member [memberDid]: the participant may be shown. */
    data class Proven(val pid: String, val memberDid: String, val seatDid: String = memberDid) : GroupCallEvent {
        // The DIDs name a person
        override fun toString(): String = "Proven"
    }

    /** This linked device asked [pid], the main device's seat of the member [memberDid], for its key. */
    data class Asked(val pid: String, val memberDid: String) : GroupCallEvent {
        override fun toString(): String = "Asked"
    }

    data class Roster(val roster: Map<String, RosterEntry>) : GroupCallEvent {
        override fun toString(): String = "Roster"
    }

    /** A lower call id of the same group was seen while this call is ours. */
    data class LowerCallSeen(val call: GroupCall, val seenAtMs: Long) : GroupCallEvent

    /** A member said that the call [callId] is over. */
    data class EndSeen(val callId: String) : GroupCallEvent

    data class SetMuted(val muted: Boolean) : GroupCallEvent

    data class SetCamera(val on: Boolean) : GroupCallEvent

    data object FlipCamera : GroupCallEvent

    data class RouteChanged(val route: CallRoute?, val routes: Set<CallRoute>) : GroupCallEvent

    data object HangUp : GroupCallEvent

    /** We are no longer in the group: the call ends here and nobody is told. */
    data object Removed : GroupCallEvent

    /** The ended screen was left. */
    data object Dismissed : GroupCallEvent

    /** The monotonic clock moved: timers are due. */
    data object Tick : GroupCallEvent
}

/** What the screen shows of a member of the roster. */
data class RosterEntry(val name: String, val avatar: AvatarRef?, val chatId: String? = null, val firstDid: String? = null) {
    override fun toString(): String = "RosterEntry"
}

/** What the runtime carries out for the manager; the answers come back as events. */
sealed interface GroupCallEffect {
    /** Opens the room with the mediator. */
    data class OpenRoom(val token: Int, val ourDid: String, val callId: String) : GroupCallEffect {
        override fun toString(): String = "OpenRoom"
    }

    /** Tells the group the call began: queues the `gcall-start`. */
    data class AnnounceStart(val start: GroupCallStart) : GroupCallEffect

    /** Tells the group the call is over: queues the held `gcall-end`. */
    data class AnnounceEnd(val groupId: String, val callId: String) : GroupCallEffect

    /** Asks the mediator for a seat, under a new pseudonym. */
    data class RequestJoin(val token: Int, val callId: String) : GroupCallEffect

    /** Connects the media with what the grant of attempt [token] says. */
    data class ConnectMedia(val token: Int, val callId: String) : GroupCallEffect

    data class Disconnect(val callId: String) : GroupCallEffect

    data class SetMicrophone(val enabled: Boolean) : GroupCallEffect

    data class SetCamera(val enabled: Boolean) : GroupCallEffect

    data object FlipCamera : GroupCallEffect

    /** Publishes [sourceId] as the screen track, or stops for null; a failure comes back as [GroupCallEvent.ScreenShareEnded]. */
    data class SetScreenShare(val sourceId: String?) : GroupCallEffect

    /** This device took part in the call: the chat's row says so. */
    data class MarkJoined(val callId: String) : GroupCallEffect

    /** No strip, header or tap of this run of the app follows [callId] again. */
    data class Hide(val callId: String) : GroupCallEffect

    /** The call this one gives way to, when two were started at once: join it next, [muted] as the person left this one. */
    data class JoinLower(val call: GroupCall, val muted: Boolean) : GroupCallEffect

    /** The call [callId], which a tap on a call button joined, had nobody in it: another open call of [groupId] is joined in its place, or one is started. */
    data class StartInstead(val callId: String, val groupId: String) : GroupCallEffect

    /** The call is over and every effect of its end came before this one. */
    data object Concluded : GroupCallEffect

    /** The media came back after a drop: keys go out again and are asked for. */
    data object Rekey : GroupCallEffect
}
