package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.domain.call.CallRoute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** What a group call surface (the screen, the chat, the ring) may do and observe: the one door from `ui/` to the group call layer. */
interface GroupCallController {
    val state: StateFlow<GroupCallState>

    /** The pictures of the call. */
    val video: GroupCallVideo

    /** The mediator session lists `gcall/1`: the only case in which a chat offers to start a group call. A join needs no session. */
    val available: StateFlow<Boolean>

    /** Whether this device can be in a group call: only the main one can, since the members send the call's keys to its group DID alone. */
    suspend fun worksHere(): Boolean

    suspend fun callOf(callId: String): GroupCall?

    /** The name of the group chat [groupId], for the call screen's title. */
    suspend fun groupName(groupId: String): String?

    /** The calls of [groupId], live ones first; the chat's rows and strip read this. */
    fun callsOf(groupId: String): Flow<List<GroupCall>>

    /** How many are in [call]'s room now, on the route a join of it takes, for the strip, which can wait as long as a join does. */
    suspend fun peek(call: GroupCall): GroupCallPeek

    /** One peek of [call]'s room by someone who asks no further: its route is kept apart meanwhile, and no answer within [PEEK_BUDGET_MS] is unknown. */
    suspend fun peekOnce(call: GroupCall): GroupCallPeek

    /** The lowest open call of [groupId] other than [except] that a start joins instead, or null when a start is right. It asks each room. */
    suspend fun callToJoin(groupId: String, except: String? = null): String?

    /** The strip or a tap starts asking about [call]'s room: the route keeps it apart until the matching [stopPeeking]. */
    fun startPeeking(call: GroupCall)

    /** The strip or a tap stopped asking about [call]'s room: what the route kept apart for it is given back once nobody asks. */
    fun stopPeeking(call: GroupCall)

    /** [groupId] is reached over a mailbox or the device uses Tor, so the call needs the person's IP warning first. */
    suspend fun needsWarning(groupId: String): Boolean

    /** The group has someone to call and we are in it. */
    suspend fun canCall(groupId: String): Boolean

    /** Starts a call in [groupId]; why not, or null once it is on its way. What refuses it from then on shows in [state] as an ended call with its failure. */
    suspend fun start(groupId: String, video: Boolean, warned: Boolean = false): GroupCallFailure?

    /** Joins the call [join] names, with the answer of [start]. */
    suspend fun join(join: GroupCallJoin, warned: Boolean = false): GroupCallFailure?

    fun setMuted(muted: Boolean)

    fun setCamera(on: Boolean)

    fun flipCamera()

    /** Shares the screen or window [sourceId], or stops sharing for null. */
    fun setScreenShare(sourceId: String?)

    fun setRoute(route: CallRoute)

    fun hangUp()

    /** A member said that the call [callId] is over: a call we are alone in is left. */
    fun onEndSeen(callId: String)

    /** The ended screen was left. */
    fun dismiss()

    /** The call screen came or went. A visible one lifts the background restriction: a host start the platform refused is tried again. */
    fun onScreenVisible(visible: Boolean)

    /** The screen shows the pictures of the pseudonyms [visible], [focused] in full quality: the others stay audio only. */
    fun showVideoOf(visible: Set<String>, focused: String?)
}
