package com.nyx.nyxchat.ui.gcall

import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.gcall.GroupCallSightings
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.gcall.STRIP_GRACE_MS
import com.nyx.nyxchat.domain.gcall.STRIP_UNANSWERED_MS
import com.nyx.nyxchat.domain.gcall.firstOnOf
import com.nyx.nyxchat.domain.gcall.joinsInstead
import com.nyx.nyxchat.domain.gcall.openCalls
import com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.ui.chat.ChatRow
import com.nyx.nyxchat.ui.chat.buildChatRows
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

/** A group with a call on offers one Join of that call, and a start of the group joins it instead of opening a second room. */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupCallJoinTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private fun call(id: String, ageMs: Long = 0, status: GroupCallStatus = GroupCallStatus.LIVE): GroupCall {
        val at = System.currentTimeMillis() - ageMs
        return GroupCall(id, "g", "did:peer:2.s", GroupCallMedia.AUDIO, status, ByteArray(32).takeIf { status == GroupCallStatus.LIVE }, at, at, null, ownStart = false, joinedAtMs = null)
    }

    @Test
    fun `the header joins the call the strip shows or returns to ours, and offers the starts only when none is on`() {
        val live = call("c")
        listOf(
            Triple(GroupCallEntry.READY, null, null) to GroupCallHeader.Call,
            Triple(GroupCallEntry.WARNED, null, null) to GroupCallHeader.Call,
            Triple(GroupCallEntry.HIDDEN, null, null) to GroupCallHeader.Hidden,
            Triple(GroupCallEntry.READY, live, null) to GroupCallHeader.Join("c", inIt = false),
            Triple(GroupCallEntry.HIDDEN, live, null) to GroupCallHeader.Join("c", inIt = false),
            Triple(GroupCallEntry.READY, live, "c") to GroupCallHeader.Join("c", inIt = true),
            Triple(GroupCallEntry.READY, live, "d") to GroupCallHeader.Join("d", inIt = true),
            Triple(GroupCallEntry.READY, null, "d") to GroupCallHeader.Join("d", inIt = true),
        ).forEach { (input, expected) ->
            val (entry, shown, engaged) = input
            assertEquals("$entry, shown ${shown?.callId}, in $engaged", expected, groupCallHeader(entry, shown, engaged))
        }
    }

    @Test
    fun `a start joins a call the strip has not shown yet only while someone may be in it`() {
        val left = 1_000L
        listOf(
            Triple(GroupCallPeek(2), 600_000L, null) to true,
            Triple(GroupCallPeek(0), 5_000L, null) to true,
            Triple(GroupCallPeek(0), STRIP_GRACE_MS + 5_000, null) to false,
            Triple(GroupCallPeek(null), 30_000L, null) to true,
            Triple(GroupCallPeek(null), STRIP_UNANSWERED_MS + 5_000, null) to false,
            Triple(GroupCallPeek(0), 600_000L, left) to false,
            Triple(GroupCallPeek(2), 600_000L, left) to true,
            Triple(GroupCallPeek(null), 600_000L, left) to true,
            Triple(GroupCallPeek(null), 600_000L, GroupCallSightings.LEFT_LIVE_MS) to false,
        ).forEach { (input, joins) ->
            val (answer, age, leftAgo) = input
            val call = call("c", ageMs = age)
            val now = call.receivedAtMs + age
            assertEquals("count ${answer.count}, age $age, left $leftAgo ago", joins, joinsInstead(call, answer, now, leftAgo?.let { now - it }))
        }
    }

    private fun controller(calls: List<GroupCall>, answers: Map<String, GroupCallPeek>, state: GroupCallState = GroupCallState(), sightings: GroupCallSightings = GroupCallSightings()): GroupCallController = mock {
        onBlocking { callToJoin(eq("g"), anyOrNull()) } doSuspendableAnswer {
            firstOnOf(openCalls(calls, sightings.hidden.value), sightings::leftLiveAt, System::currentTimeMillis) { answers[it.callId] ?: GroupCallPeek(null) }?.callId
        }
        on { this.state } doReturn MutableStateFlow(state)
    }

    @Test
    fun `a lock while a ring is answered does not say the call works on the main device only`() = runTest {
        val locked = GroupCallViewModel({ throw KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE) }, mock(), mock(), mock())

        assertTrue(locked.worksHere())
    }

    @Test
    fun `a join tells the call layer whether the person confirmed the sheet`() = runTest {
        listOf(false, true).forEach { warned ->
            val controller: GroupCallController = mock { onBlocking { join(any(), any()) } doReturn null }
            val join = GroupCallJoin("c", GroupCallOrigin.RING)
            GroupCallViewModel({ controller }, mock(), mock(), mock()).join(join, warned) {}

            verify(controller).join(join, warned)
        }
    }

    private fun viewModel(controller: GroupCallController, sightings: GroupCallSightings = GroupCallSightings()) = ChatGroupCallViewModel(dagger.Lazy { controller }, ObserveTorForAllUseCase(FakeMediatorRouteRepository()), mock(), sightings)

    @Test
    fun `a tap on call joins the open room of the group, in id order, and never starts one beside it`() = runTest {
        data class Case(val case: String, val calls: List<GroupCall>, val answers: Map<String, GroupCallPeek>, val joins: String?, val state: GroupCallState = GroupCallState(), val hidden: Set<String> = emptySet())
        val old = 600_000L
        listOf(
            Case("no call", emptyList(), emptyMap(), null),
            Case("an ended call", listOf(call("c", status = GroupCallStatus.ENDED)), emptyMap(), null),
            Case("a fresh call with no answer", listOf(call("c")), emptyMap(), "c"),
            Case("an old call with people in it", listOf(call("c", ageMs = old)), mapOf("c" to GroupCallPeek(3)), "c"),
            Case("an old empty room", listOf(call("c", ageMs = old)), mapOf("c" to GroupCallPeek(0)), null),
            Case("the lowest id first", listOf(call("d"), call("b")), mapOf("b" to GroupCallPeek(1), "d" to GroupCallPeek(1)), "b"),
            Case("a stale lower row does not hide a newer call", listOf(call("b", ageMs = old), call("d")), mapOf("b" to GroupCallPeek(null)), "d"),
            Case("a call the strip hid is not followed", listOf(call("b"), call("d")), emptyMap(), "d", hidden = setOf("b")),
            Case(
                "the call of this group this device is in, though not the lowest",
                listOf(call("b"), call("d")),
                emptyMap(),
                "d",
                state = GroupCallState(GroupCallPhase.ACTIVE, callId = "d", groupId = "g"),
            ),
            Case(
                "a call of another group this device is in is not this group's",
                listOf(call("c", ageMs = old)),
                mapOf("c" to GroupCallPeek(0)),
                null,
                state = GroupCallState(GroupCallPhase.ACTIVE, callId = "x", groupId = "other"),
            ),
        ).forEach { case ->
            val sightings = GroupCallSightings().apply { case.hidden.forEach(::hide) }
            assertEquals(case.case, case.joins, viewModel(controller(case.calls, case.answers, case.state, sightings)).callToJoin("g"))
        }
    }

    @Test
    fun `a tap with no call shown starts a call only when there is none to join`() {
        listOf(
            listOf(call("c")) to "join c",
            listOf(call("c", ageMs = 600_000)) to "start",
            emptyList<GroupCall>() to "start",
        ).forEach { (calls, expected) ->
            val done = mutableListOf<String>()
            viewModel(controller(calls, mapOf("c" to GroupCallPeek(0)))).callOrJoin("g", start = { done += "start" }, join = { done += "join $it" })

            assertEquals(expected, listOf(expected), done)
        }
    }

    @Test
    fun `a closed key gate answers a chat's group call reads as unknown and crashes nothing`() = runTest {
        val gate = KeyGate()
        val controller: GroupCallController = mock {
            on { state } doReturn MutableStateFlow(GroupCallState())
            onBlocking { canCall("g") } doSuspendableAnswer { gate.dbPassphrase().isNotEmpty() }
            onBlocking { needsWarning("g") } doSuspendableAnswer { gate.dbPassphrase().isEmpty() }
        }
        assertTrue(runCatching { controller.canCall("g") }.exceptionOrNull() is KeyGateClosedException)
        val viewModel = viewModel(controller)

        assertFalse(viewModel.canCall("g"))
        assertTrue(viewModel.needsWarning("g"))
    }

    @Test
    fun `a tap says it is being answered while it asks the room, and a second one does nothing meanwhile`() {
        val answer = CompletableDeferred<String?>()
        val controller: GroupCallController = mock {
            onBlocking { callToJoin(eq("g"), anyOrNull()) } doSuspendableAnswer { answer.await() }
            on { state } doReturn MutableStateFlow(GroupCallState())
        }
        val viewModel = viewModel(controller)
        val done = mutableListOf<String>()

        repeat(2) { viewModel.callOrJoin("g", start = { done += "start" }, join = { done += "join $it" }) }
        assertTrue(viewModel.asking.value)
        answer.complete("c")

        assertFalse(viewModel.asking.value)
        assertEquals(listOf("join c"), done)
    }

    @Test
    fun `a ring takes the window unless a call is on in it or its own join still waits for the person`() {
        val asked = GroupCallJoin("asked", GroupCallOrigin.STRIP)
        listOf(
            Triple(GroupCallState(), null, true),
            Triple(GroupCallState(GroupCallPhase.ACTIVE, callId = "asked"), asked, false),
            Triple(GroupCallState(), asked, false),
            Triple(GroupCallState(GroupCallPhase.ENDED, callId = "before"), asked, false),
            Triple(GroupCallState(GroupCallPhase.ENDED, callId = "asked"), asked, true),
        ).forEach { (state, join, takes) -> assertEquals("$state, $join", takes, ringTakesWindow(state, join)) }
    }

    private fun stored(id: String, joinedAtMs: Long? = null, endedAtMs: Long? = null) = GroupCall(
        id, "g", "did:peer:2.s", GroupCallMedia.AUDIO, if (endedAtMs == null) GroupCallStatus.LIVE else GroupCallStatus.ENDED, null, 1_000, 1_000, endedAtMs,
        ownStart = false, joinedAtMs = joinedAtMs,
    )

    private suspend fun rowsOf(vararg calls: GroupCall): List<CallLogRow> = viewModel(mock { on { callsOf("g") } doReturn flowOf(calls.toList()) }).rows("g").first()

    @Test
    fun `a running call this device is not in says no outcome until the strip does`() = runTest {
        fun said(rows: List<CallLogRow>) = buildChatRows(emptyList(), null, calls = rows).filterIsInstance<ChatRow.CallRow>().map { it.id to it.outcome }.toMap()
        val rows = rowsOf(stored("running"), stored("over", endedAtMs = 2_000), stored("mine", joinedAtMs = 1_500))

        assertEquals(mapOf("running" to null, "over" to CallOutcome.MISSED, "mine" to CallOutcome.ANSWERED), said(rows))
        assertEquals(CallOutcome.IN_PROGRESS, said(withLiveCall(rows, call("running")))["running"])
    }

    @Test
    fun `no length when the end lies further from the start than a room lives`() = runTest {
        val room = GroupCallRules.ROOM_LIFETIME_MS
        val rows = rowsOf(stored("talked", joinedAtMs = 2_000, endedAtMs = 1_000 + room), stored("swept", joinedAtMs = 2_000, endedAtMs = 1_001 + room))

        assertEquals(listOf(room - 1_000, null), rows.map { it.durationMs })
    }

    @Test
    fun `the row of the call that is on reads as on, not missed`() {
        fun row(id: String) = CallLogRow(id, "g", null, CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, 0, null, canCall = false)
        val rows = listOf(row("a"), row("c"))

        assertEquals(rows, withLiveCall(rows, null))
        assertEquals(listOf(CallOutcome.MISSED, CallOutcome.IN_PROGRESS), withLiveCall(rows, call("c")).map { it.outcome })
    }
}
