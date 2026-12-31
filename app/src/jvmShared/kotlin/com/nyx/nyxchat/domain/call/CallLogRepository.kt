package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.model.AvatarRef
import kotlinx.coroutines.flow.Flow

/** One row of the call log (`docs/protocols/calls.md`, "On the device"), as the Calls tab and a chat show it. */
data class CallLogRow(
    val callId: String,
    val conversationId: String,
    /** The contact's display name, or null while the conversation is gone. */
    val name: String?,
    val direction: CallDirection,
    val media: CallMedia,
    val outcome: CallOutcome,
    val startedAtMs: Long,
    /** Talk time of an answered call, or null. */
    val durationMs: Long?,
    /** A live one-to-one chat we have not blocked: the only kind a call can be placed to. */
    val canCall: Boolean,
    /** The contact's picture, or null. */
    val avatar: AvatarRef? = null,
    /** False for a group call with no end that this device was not in: until the strip answers, it says neither missed nor answered. */
    val outcomeKnown: Boolean = true,
)

interface CallLogRepository {
    /** Every call, newest first. */
    fun observeAll(): Flow<List<CallLogRow>>

    /** The calls with one contact, newest first. */
    fun observeFor(conversationId: String): Flow<List<CallLogRow>>

    /** Removes these calls from this device's log; nothing is sent to the peer. */
    suspend fun delete(callIds: List<String>)

    suspend fun deleteFor(conversationId: String)

    suspend fun clear()
}
