package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.local.database.dao.CallDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.CallEntity
import com.nyx.nyxchat.data.local.database.entity.CallSeenEntity
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallSeenMark
import com.nyx.nyxchat.domain.call.CallSeenStore
import com.nyx.nyxchat.domain.call.InterruptedCalls
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallLogEntry
import com.nyx.nyxchat.domain.call.model.CallOutcome
import kotlinx.coroutines.flow.Flow
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `call_seen` over Room (`docs/protocols/calls.md`, "State machine"). The DAO is a [dagger.Lazy]: nothing here builds
 * the database until a call path that holds the keys asks for a row.
 */
@Singleton
class RoomCallSeenStore @Inject constructor(
    private val dao: dagger.Lazy<CallDao>,
    private val wallClockMs: WallClock,
) : CallSeenStore {

    override suspend fun lookup(callId: CallId): CallSeenMark? = dao.get().seen(hash(callId))?.let { if (it.ended) CallSeenMark.ENDED else CallSeenMark.SEEN }

    override suspend fun record(callId: CallId, ended: Boolean) {
        val hash = hash(callId)
        val keepEnded = ended || dao.get().seen(hash)?.ended == true
        dao.get().putSeen(CallSeenEntity(hash, keepEnded, wallClockMs.nowMs() + CallConstants.CALL_SEEN_RETENTION_MS))
    }

    private fun hash(callId: CallId): String = MessageDigest.getInstance("SHA-256").digest(callId.value.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** The wall clock, for the display and pruning columns only; it never reaches the wire. */
fun interface WallClock {
    fun nowMs(): Long
}

/** The visible call log (`docs/protocols/calls.md`, "On the device"): written only while the keys are open. */
@Singleton
class CallLogStore @Inject constructor(
    private val dao: dagger.Lazy<CallDao>,
    private val wallClockMs: WallClock,
) {
    fun observeAll(): Flow<List<CallEntity>> = dao.get().observeAll().endOnLock()

    fun observeFor(conversationId: String): Flow<List<CallEntity>> = dao.get().observeFor(conversationId).endOnLock()

    suspend fun write(entry: CallLogEntry) {
        val now = wallClockMs.nowMs()
        val existing = dao.get().get(entry.callId.value)
        val finished = entry.outcome != CallOutcome.IN_PROGRESS
        dao.get().put(
            CallEntity(
                callId = entry.callId.value,
                conversationId = entry.conversationId,
                direction = entry.direction.name,
                media = entry.media.name,
                outcome = entry.outcome.name,
                createdAt = existing?.createdAt ?: now,
                connectedAt = existing?.connectedAt ?: now.takeIf { entry.connected },
                // A call filed and then answered after all is open again
                endedAt = if (finished) existing?.endedAt ?: now else null,
            ),
        )
    }

    suspend fun drop(callId: CallId) = dao.get().delete(callId.value)

    suspend fun drop(callIds: List<String>) = dao.get().deleteAll(callIds)

    suspend fun dropForConversation(conversationId: String) = dao.get().deleteForConversation(conversationId)

    suspend fun dropAll() = dao.get().clearVisible()

    /**
     * At the first start with keys open: a call still in progress from before the process died is over.
     * Returns the ones young enough to get the best-effort `end{failed}` ([InterruptedCalls.shouldSendEnd]): those we placed or that had
     * connected. For a call that only rang here an `end` would tell its caller that this phone is on and saw it.
     */
    suspend fun failInterrupted(): List<CallEntity> {
        val now = wallClockMs.nowMs()
        val interrupted = dao.get().inProgress()
        dao.get().failInterrupted(now)
        return interrupted.filter { (it.direction == CallDirection.OUTGOING.name || it.connectedAt != null) && InterruptedCalls.shouldSendEnd(it.createdAt, now) }
    }

    /** The daily prune: log rows past 90 days and `call_seen` rows past their expiry. */
    suspend fun prune() {
        val now = wallClockMs.nowMs()
        dao.get().pruneBefore(now - CallConstants.CALL_LOG_RETENTION_MS)
        dao.get().pruneSeen(now)
    }
}
