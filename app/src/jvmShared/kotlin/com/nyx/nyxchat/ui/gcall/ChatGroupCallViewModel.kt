package com.nyx.nyxchat.ui.gcall

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.domain.gcall.GroupCallSightings
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.gcall.PEEK_BUDGET_MS
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.domain.whistle.MailboxDids
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.random.Random

/** What a group chat offers for calls: nothing, a call, or a call behind the warning that it shows the phone's IP address to the call server. */
enum class GroupCallEntry { HIDDEN, READY, WARNED }

/** What the header offers: nothing unless the group can be called and the mediator lists group calls; behind the IP warning on Tor or a mailbox. */
fun groupCallEntry(callable: Boolean, listed: Boolean, tor: Boolean, mailbox: Boolean): GroupCallEntry = when {
    !callable || !listed -> GroupCallEntry.HIDDEN
    tor || mailbox -> GroupCallEntry.WARNED
    else -> GroupCallEntry.READY
}

/** What the header and the menu offer for calls: nothing, the voice and video starts, or one Join of the call that is on. */
sealed interface GroupCallHeader {
    data object Hidden : GroupCallHeader

    data object Call : GroupCallHeader

    /** [inIt]: this device is in the call, so the button returns to it. */
    data class Join(val callId: String, val inIt: Boolean) : GroupCallHeader
}

/**
 * A call the strip shows takes the place of the starts, whatever the entry: a group never gets a second call while one is on. The call
 * this device is in, [engagedCallId] of this group, comes first, even when it is not the one the others follow.
 */
fun groupCallHeader(entry: GroupCallEntry, live: GroupCall?, engagedCallId: String?): GroupCallHeader = when {
    engagedCallId != null -> GroupCallHeader.Join(engagedCallId, inIt = true)
    live != null -> GroupCallHeader.Join(live.callId, inIt = false)
    entry == GroupCallEntry.HIDDEN -> GroupCallHeader.Hidden
    else -> GroupCallHeader.Call
}

/**
 * Whether a start of the group joins [call] instead, for a call the strip has not shown yet: with people in its room, while its
 * starter may still be connecting, with no answer while the strip would still show it, or with no answer within
 * [GroupCallSightings.LEFT_LIVE_MS] of our leaving it with others in it ([leftAt]). A definite empty answer ends that window.
 */
fun joinsInstead(call: GroupCall, answer: GroupCallPeek, nowMs: Long, leftAt: Long? = null): Boolean {
    if (leftAt != null && nowMs - leftAt < GroupCallSightings.LEFT_LIVE_MS && answer.count == null) return true
    val age = nowMs - call.receivedAtMs
    return when (val count = answer.count) {
        null -> age < STRIP_UNANSWERED_MS
        else -> count > 0 || age < STRIP_GRACE_MS
    }
}

/**
 * The open calls of a group a strip, the header or a tap may follow, lowest call id first (`docs/protocols/group-calls.md`, "The strip"):
 * live, with their secret, and not [hidden] by a strip in this run of the app. Every member sorts the same way, so all land in one room.
 */
fun openCalls(all: List<GroupCall>, hidden: Set<String>): List<GroupCall> = all.filter { it.status == GroupCallStatus.LIVE && it.secret != null && it.callId !in hidden }.sortedBy { it.callId }

/** The call a group's strip follows: the one this device is in, [engagedCallId], else the lowest open call. */
fun followedCall(all: List<GroupCall>, hidden: Set<String>, engagedCallId: String?): GroupCall? = all.firstOrNull { it.callId == engagedCallId && it.secret != null } ?: openCalls(all, hidden).firstOrNull()

/** The chat's call rows, with the call the strip shows marked as on: it is not missed while it can still be joined. */
fun withLiveCall(rows: List<CallLogRow>, live: GroupCall?): List<CallLogRow> = if (live == null) rows else rows.map { if (it.callId == live.callId) it.copy(outcome = CallOutcome.IN_PROGRESS) else it }

/** The shortest wait between two peeks of a shown strip's room; each wait is drawn up to [STRIP_PEEK_MAX_MS], so members' peeks do not line up. */
const val STRIP_PEEK_MIN_MS = 4_000L

const val STRIP_PEEK_MAX_MS = 5_000L

/** An empty room this soon after the start may only be a starter that has not connected yet: such an answer hides nothing. */
const val STRIP_GRACE_MS = 15_000L

/** How long a strip shows with no whole peek answer: since the start, or since the last answer that found someone in the room. */
const val STRIP_UNANSWERED_MS = 120_000L

/** How soon after we leave a call the strip's room is peeked, drawn within these bounds so members' peeks do not line up. */
const val AFTER_LEAVING_MIN_MS = 3_000L

const val AFTER_LEAVING_MAX_MS = 5_000L

/** How often a strip we are in the call of checks that we still are. */
private const val IN_CALL_POLL_MS = 1_000L

/**
 * The strip's call. A start alone is not enough, since the end is quiet and may never come (`docs/protocols/group-calls.md`, "Group frames"):
 * the room is peeked while the strip shows, every 4 to 5 s. It hides, and is not peeked again, on one empty answer, leaving out those
 * of the first [STRIP_GRACE_MS] after the start. An answer
 * that is unknown (offline, 404, refused, busy) keeps the strip and waits at least as long as the server asked, but only for
 * [STRIP_UNANSWERED_MS] past the start or the last answer that found someone; then the strip hides with no further peek. The call this
 * device is in always shows, and each pass in it counts as an answer that found someone. A call we left with others in it counts as
 * one too for [GroupCallSightings.LEFT_LIVE_MS] after we left ([leftLiveAt]): an unknown answer of that time keeps it, and an empty
 * answer hides it even within [STRIP_GRACE_MS], as we just saw the call. The room is peeked once [afterLeaving] after we
 * leave. The end of the call hides the strip whenever it comes, as the call stops being live.
 *
 * A call the strip hides is handed to [hidden]: the group follows its next open call. The room is held ([startPeeking]) while its
 * call shows. The caller collects it only while the chat is on screen, so nothing is peeked in the background.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun stripOf(
    live: Flow<GroupCall?>,
    peek: suspend (GroupCall) -> GroupCallPeek,
    isIn: (String) -> Boolean,
    now: () -> Long,
    leftLiveAt: (String) -> Long? = { null },
    startPeeking: (GroupCall) -> Unit = {},
    stopPeeking: (GroupCall) -> Unit = {},
    hidden: (GroupCall) -> Unit = {},
    period: () -> Long = { Random.nextLong(STRIP_PEEK_MIN_MS, STRIP_PEEK_MAX_MS + 1) },
    afterLeaving: () -> Long = { Random.nextLong(AFTER_LEAVING_MIN_MS, AFTER_LEAVING_MAX_MS + 1) },
): Flow<GroupCall?> = live.distinctUntilChangedBy { it?.callId }.transformLatest { call ->
    if (call == null) {
        emit(null)
        return@transformLatest
    }
    startPeeking(call)
    try {
        peekWhileShown(call, peek, isIn, now, leftLiveAt, period, afterLeaving)
    } finally {
        stopPeeking(call)
    }
    hidden(call)
}

private suspend fun FlowCollector<GroupCall?>.peekWhileShown(
    call: GroupCall,
    peek: suspend (GroupCall) -> GroupCallPeek,
    isIn: (String) -> Boolean,
    now: () -> Long,
    leftLiveAt: (String) -> Long?,
    period: () -> Long,
    afterLeaving: () -> Long,
) {
    var answeredAt = maxOf(call.receivedAtMs, leftLiveAt(call.callId) ?: 0L)
    var wasIn = false
    while (true) {
        if (isIn(call.callId)) {
            wasIn = true
            answeredAt = now()
            emit(call)
            // Polled, so the room is peeked soon after we leave instead of at the end of the wait
            var waited = 0L
            val wait = period()
            while (waited < wait && isIn(call.callId)) {
                val step = minOf(IN_CALL_POLL_MS, wait - waited)
                delay(step)
                waited += step
            }
            continue
        }
        if (wasIn) {
            wasIn = false
            answeredAt = maxOf(answeredAt, now())
            delay(afterLeaving())
            continue
        }
        val answer = peek(call)
        val at = now()
        val count = answer.count
        val leftAt = leftLiveAt(call.callId)
        val justLeft = leftAt != null && at - leftAt < GroupCallSightings.LEFT_LIVE_MS
        if (count != null && count > 0) {
            answeredAt = at
        } else if (count == 0 && (justLeft || at - call.receivedAtMs >= STRIP_GRACE_MS)) {
            break
        }
        val left = STRIP_UNANSWERED_MS - (now() - answeredAt)
        if (left <= 0) break
        emit(call)
        val wait = maxOf(period(), answer.retryAfterMs ?: 0L)
        if (wait >= left) {
            delay(left)
            break
        }
        delay(wait)
    }
    emit(null)
}

/**
 * The group chat's door to group calls: whether the header offers them, the chat's call rows and strip, and the start. Kept out
 * of `ChatViewModel` so the call layer is built only when a group chat shows its call controls.
 */
@HiltViewModel
class ChatGroupCallViewModel @Inject constructor(
    private val controller: dagger.Lazy<GroupCallController>,
    observeTorForAll: ObserveTorForAllUseCase,
    private val mailboxDids: MailboxDids,
    private val sightings: GroupCallSightings,
) : ViewModel() {
    private val torForAll: StateFlow<Boolean> = observeTorForAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val listed: StateFlow<Boolean> get() = controller.get().available

    val tor: StateFlow<Boolean> get() = torForAll

    suspend fun isMailbox(did: String?): Boolean = did != null && unlessLocked(false) { mailboxDids.isMailbox(did) }

    fun entry(callable: Boolean, listed: Boolean, tor: Boolean, mailbox: Boolean): GroupCallEntry = groupCallEntry(callable, listed, tor, mailbox)

    /** Another call is on: a second one cannot be placed or joined. */
    fun isBusy(): Boolean = controller.get().state.value.isEngaged

    /** This device is in [callId] right now: the strip returns to it instead of joining. */
    fun isIn(callId: String): Boolean = controller.get().state.value.let { it.isEngaged && it.callId == callId }

    /** The id of the call of [groupId] this device is in, or null. */
    fun engagedCallIdIn(groupId: String): Flow<String?> = controller.get().state.map { if (it.isEngaged && it.groupId == groupId) it.callId else null }.distinctUntilChanged()

    /** The live call of [groupId] that someone is in, if any, for the strip. */
    fun live(groupId: String): Flow<GroupCall?> = stripOf(
        combine(controller.get().callsOf(groupId), sightings.hidden, engagedCallIdIn(groupId), ::followedCall),
        peek = { controller.get().peek(it) },
        isIn = ::isIn,
        now = System::currentTimeMillis,
        leftLiveAt = sightings::leftLiveAt,
        startPeeking = { controller.get().startPeeking(it) },
        stopPeeking = { controller.get().stopPeeking(it) },
        hidden = { sightings.hide(it.callId) },
    )

    /**
     * The call a start of [groupId] joins instead, for a tap that came before the strip showed it; null when a start is right. The call
     * this device is in comes first; then the open calls in id order, each peeked for [PEEK_BUDGET_MS] at most, the first that
     * [joinsInstead] says is on.
     */
    suspend fun callToJoin(groupId: String): String? {
        val calls = controller.get()
        calls.state.value.takeIf { it.isEngaged && it.groupId == groupId }?.callId?.let { return it }
        for (call in openCalls(calls.callsOf(groupId).firstOrNull().orEmpty(), sightings.hidden.value)) {
            // Read before the peek, so a peek that takes its whole budget does not age the call past a rule
            val at = System.currentTimeMillis()
            calls.startPeeking(call)
            val answer = try {
                withTimeoutOrNull(PEEK_BUDGET_MS) { calls.peek(call) } ?: GroupCallPeek(null)
            } finally {
                calls.stopPeeking(call)
            }
            if (joinsInstead(call, answer, at, sightings.leftLiveAt(call.callId))) return call.callId
        }
        return null
    }

    private val answering = MutableStateFlow(false)

    /** A tap on a call button still asks the rooms whether a call is on; the strip says so meanwhile. */
    val asking: StateFlow<Boolean> = answering.asStateFlow()

    /**
     * A tap on a group's call button with no call shown yet: [join] the call that is on ([callToJoin]), else [start] one. A tap while
     * the last one is still [asking] does nothing.
     */
    fun callOrJoin(groupId: String, start: () -> Unit, join: (String) -> Unit) {
        if (!answering.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            val open = try {
                callToJoin(groupId)
            } finally {
                answering.value = false
            }
            if (open != null) join(open) else start()
        }
    }

    /** The group's calls as the call rows of the chat. */
    fun rows(groupId: String): Flow<List<CallLogRow>> = controller.get().callsOf(groupId).map { all -> all.map(::rowOf) }

    suspend fun worksHere(): Boolean = unlessLocked(false) { controller.get().worksHere() }

    suspend fun canCall(groupId: String): Boolean = unlessLocked(false) { controller.get().canCall(groupId) }

    suspend fun needsWarning(groupId: String): Boolean = unlessLocked(true) { controller.get().needsWarning(groupId) }

    /** Starts the call; [onResult] hears why the call layer did not take it, or null once it did. A locked app says nothing: the PIN screen is in front. */
    fun start(groupId: String, video: Boolean, warned: Boolean, onResult: (GroupCallFailure?) -> Unit) {
        viewModelScope.launch { unlessLocked(Unit) { onResult(controller.get().start(groupId, video, warned)) } }
    }

    private fun rowOf(call: GroupCall): CallLogRow {
        val joined = call.joinedAtMs != null
        val duration = if (joined && call.endedAtMs != null) (call.endedAtMs - call.joinedAtMs!!).coerceAtLeast(0) else null
        return CallLogRow(
            callId = call.callId,
            conversationId = call.groupId,
            name = null,
            direction = if (call.ownStart) CallDirection.OUTGOING else CallDirection.INCOMING,
            media = if (call.media == GroupCallMedia.VIDEO) CallMedia.VIDEO else CallMedia.AUDIO,
            outcome = if (joined) CallOutcome.ANSWERED else CallOutcome.MISSED,
            startedAtMs = call.startedAtMs,
            durationMs = duration,
            canCall = false,
        )
    }
}
