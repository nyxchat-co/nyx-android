package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.CallEngagement
import com.nyx.nyxchat.data.call.CallSystem
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.diag.DiagGroupJoin
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.websocket.control.MediatorConnection
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.call.CallHandledHow
import com.nyx.nyxchat.domain.call.CallHandledSync
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallFrameKeys
import com.nyx.nyxchat.domain.gcall.GroupCallGatePort
import com.nyx.nyxchat.domain.gcall.GroupCallGrant
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallJoinResult
import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallMediaEvent
import com.nyx.nyxchat.domain.gcall.GroupCallMediaPort
import com.nyx.nyxchat.domain.gcall.GroupCallOpenResult
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallPairCipher
import com.nyx.nyxchat.domain.gcall.GroupCallParticipant
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.gcall.GroupCallSeats
import com.nyx.nyxchat.domain.gcall.GroupCallSightings
import com.nyx.nyxchat.domain.gcall.GroupCallStart
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.repository.ControlFlushSummary
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.navia_core.DiagCode
import java.util.Base64

/** How [GroupCallRuntime] tells the group of a call it starts (`docs/protocols/group-calls.md`, "Group frames"). */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupCallRuntimeTest {

    private companion object {
        const val GROUP_ID = "group-1"
        const val OUR_GROUP_DID = "did:peer:2.Ez6LSourGroup"
        const val MEMBER_DID = "did:peer:2.Ez6LSmember"
        const val MEMBER_DEVICE = "did:peer:2.Ez6LSmemberDesktop"
        const val OUR_DEVICE = "did:peer:2.Ez6LSourDesktop"
        const val MOVED_GROUP_DID = "did:peer:2.Ez6LSourMovedGroup"
        const val MOVED_MEMBER_DID = "did:peer:2.Ez6LSmemberMoved"
    }

    /** What the runtime asked of the control outbox, in order. */
    private class RecordingOutbox(unused: ControlOutboxRepository = mock()) : ControlOutboxRepository by unused {
        val asked = mutableListOf<String>()
        var start: GroupCallStart? = null

        /** Every flush waits for it. */
        var flushing: CompletableDeferred<Unit>? = null

        /** The lock has closed the database. */
        var closed = false

        override suspend fun startGroupCall(start: GroupCallStart): Boolean {
            check(!closed)
            asked += "start"
            this.start = start
            return true
        }

        override suspend fun endGroupCall(groupId: String, callId: String) {
            check(!closed)
            asked += "end"
        }

        /** Whether a member got the start. */
        var startLeft = false

        override suspend fun groupStartLeft(callId: String): Boolean = startLeft

        override suspend fun flush(cause: FlushCause?): ControlFlushSummary {
            asked += "flush"
            flushing?.await()
            return ControlFlushSummary(sent = 0, dropped = 0, owed = 0)
        }
    }

    private val grant = GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)

    private fun liveCall(id: String, ageMs: Long, secret: ByteArray = ByteArray(32)): GroupCall {
        val at = System.currentTimeMillis() - ageMs
        return GroupCall(id, GROUP_ID, MEMBER_DID, GroupCallMedia.AUDIO, GroupCallStatus.LIVE, secret, at, at, null, ownStart = false, joinedAtMs = null)
    }

    private open class Gate(private val grant: GroupCallGrant?) : GroupCallGatePort {
        override suspend fun open(ourDid: String, room: String, roomAuth: String): GroupCallOpenResult = GroupCallOpenResult.Opened

        override suspend fun join(room: String, auth: String, pid: String, failed: Int): GroupCallJoinResult = grant?.let { GroupCallJoinResult.Granted(it) } ?: GroupCallJoinResult.Failed(GroupCallFailure.UNAVAILABLE)
    }

    private open class HoldingGate(grant: GroupCallGrant?) : Gate(grant) {
        var held = 0

        override fun hold(room: String) {
            held++
        }

        override fun release(room: String) {
            held--
        }
    }

    /** A room that connects at once, records the data messages it is asked to send and holds the frame keys it is given. */
    private class Room : GroupCallMediaPort by mock() {
        val emitted = MutableSharedFlow<GroupCallMediaEvent>(extraBufferCapacity = 16)
        val sent = mutableListOf<Pair<String, ByteArray>>()
        val keys = HashMap<String, ByteArray>()
        var ownPid: String? = null
        var isOpen = false
        val pids = mutableListOf<String>()
        var inRoom = emptySet<String>()

        /** How many of the next connects fail. */
        var failures = 0

        /** What each connect was handed to ask whether its call is confirmed and on. */
        val confirmations = mutableListOf<() -> Boolean>()
        override val events = emitted
        override val frameKeys = object : GroupCallFrameKeys {
            override fun setKey(pid: String, material: ByteArray, index: Int) {
                keys[pid] = material
            }

            override fun ratchet(pid: String, index: Int): ByteArray? = null

            override fun dropKey(pid: String) {
                keys.remove(pid)
            }
        }

        override suspend fun connect(grant: GroupCallGrant, pid: String, ratchetSalt: ByteArray, confirmed: () -> Boolean) {
            ownPid = pid
            pids += pid
            if (failures-- > 0) {
                emitted.emit(GroupCallMediaEvent.Dropped(GroupCallFailure.UNAVAILABLE))
                return
            }
            isOpen = true
            confirmations += confirmed
            emitted.emit(GroupCallMediaEvent.Connected)
        }

        override suspend fun disconnect() {
            isOpen = false
        }

        override fun participants() = inRoom
        override fun setMicrophone(enabled: Boolean) = Unit
        override fun setCamera(enabled: Boolean) = Unit

        override suspend fun sendData(pid: String, payload: ByteArray): Boolean {
            sent += pid to payload
            return true
        }

        /** The roots that the messages sent to [pid] name for us. */
        fun rootsSentTo(pid: String, secret: ByteArray): Set<String> = sent.filter { it.first == pid }.mapNotNull { (_, packet) ->
            val body = GroupCallEnvelope.open(GroupCallSecrets.dcKey(secret), ownPid!!, pid, packet)!!
            if (body.isEmpty()) null else JSONObject(String(body)).optString("root").ifEmpty { null }
        }.toSet()

        /** The kind of message each packet sent to [pid] holds, a cover being `cover`. */
        fun kindsSentTo(pid: String, secret: ByteArray): List<String> = sent.filter { it.first == pid }.map { (_, packet) ->
            val body = GroupCallEnvelope.open(GroupCallSecrets.dcKey(secret), ownPid!!, pid, packet)!!
            if (body.isEmpty()) "cover" else JSONObject(String(body)).getString("t")
        }
    }

    /** What the joiner [pid] sends us: [body] in a packet sealed under the call's data-channel key. */
    private fun packetFrom(pid: String, to: String, secret: ByteArray, body: ByteArray): ByteArray = GroupCallEnvelope.seal(GroupCallSecrets.dcKey(secret), pid, to, body)!!

    /** The seats of the device lists: [devices] names the linked ones, ours and the member's, [keys] the identity keys pinned. */
    private class Seats(private val own: String? = OUR_GROUP_DID) : GroupCallSeats {
        val devices = MutableStateFlow(emptyMap<String, String>())
        val keys = MutableStateFlow(emptyMap<String, String>())

        /** Whether no call may be joined from [own] now. */
        var isRefused = false

        override suspend fun ours(root: String) = own.takeUnless { isRefused }
        override suspend fun standing(root: String) = own
        override suspend fun of(roots: List<String>) = roots.associateWith { it } + devices.value.filterValues { it in roots }
        override suspend fun siblings(root: String, ours: String) = (devices.value.filterValues { it == root }.keys + root) - ours
        override fun changes(ours: String) = combine(devices, keys) { _, pinned -> pinned }
    }

    /** How often the pairs the cipher holds back were released, and kept held by a call that began. */
    private var released = 0
    private var kept = 0

    /** The pair ratchet as the identity: what is sealed is what opens. */
    private val clearCipher = object : GroupCallPairCipher {
        override suspend fun seal(ourDid: String, peerDid: String, plaintext: ByteArray): ByteArray = plaintext
        override suspend fun open(ourDid: String, peerDid: String, ciphertext: ByteArray, accept: (ByteArray) -> Boolean): ByteArray? = ciphertext.takeIf(accept)

        override fun keepHeld() {
            kept++
        }

        override suspend fun releaseHeld() {
            released++
        }
    }

    private val groups: GroupRepository = mock {
        onBlocking { getOurGroupDid(GROUP_ID) } doReturn OUR_GROUP_DID
        onBlocking { getOtherMemberDids(GROUP_ID) } doReturn listOf(MEMBER_DID)
        on { getGroupMembers(any()) } doReturn flowOf(listOf(GroupMember("Member", MEMBER_DID), GroupMember("Us", OUR_GROUP_DID)))
    }

    private val calls: GroupCallRepository = mock { on { observeFor(any()) } doReturn flowOf(emptyList()) }

    private val control: MediatorControlClient = mock()

    private val sightings = GroupCallSightings()

    init {
        val connection: MediatorConnection = mock { on { lists(MediatorFeature.GCALL) } doReturn true }
        whenever(control.connection).thenReturn(MutableStateFlow(connection))
    }

    private fun TestScope.runtime(
        outbox: RecordingOutbox,
        gate: GroupCallGatePort = Gate(null),
        media: GroupCallMediaPort = mock(),
        system: CallSystem = mock { on { audio } doReturn emptyFlow() },
        engagement: CallEngagement = CallEngagement(),
        tor: MutableStateFlow<Boolean> = MutableStateFlow(false),
        locked: Boolean = false,
        rings: GroupRingSender = mock(),
        usable: () -> Boolean = { true },
        seats: GroupCallSeats = Seats(),
        mailbox: String? = null,
        /** A DID of ours that cannot be told from a mailbox. */
        unknown: String? = null,
        handled: CallHandledSync = CallHandledSync.None,
        introductions: Introductions? = null,
    ): GroupCallRuntime {
        val auth: AuthenticationStateManager = mock { on { isLocked } doReturn MutableStateFlow(locked) }
        val mailboxes: MailboxLinks = mock {
            onBlocking { owns(any()) } doAnswer { it.getArgument<String>(0) == mailbox }
            onBlocking { mustStayOffMain(any()) } doAnswer { it.getArgument<String>(0) == mailbox || it.getArgument<String>(0) == unknown }
        }
        return GroupCallRuntime(
            gate = gate,
            calls = calls,
            outbox = { outbox },
            groups = { groups },
            media = media,
            video = mock(),
            cipher = { clearCipher },
            engagement = engagement,
            system = { system },
            surface = { mock() },
            monotonic = { testScheduler.currentTime },
            mailboxes = { mailboxes },
            routeStore = mock<MediatorRouteStore> {
                on { isTor } doAnswer { tor.value }
                on { torForAll } doReturn tor
            },
            conversations = { mock() },
            sightings = sightings,
            auth = { auth },
            session = { SessionUsableCheck(usable) },
            seats = { seats },
            rings = { rings },
            control = control,
            scope = backgroundScope,
            handled = { handled },
            introductions = introductions?.let { { it } },
        ).also { runCurrent() }
    }

    @Test
    fun `a start is announced once the starter's room connected, and sent at once, not left for the next reconnect`() = runTest {
        val outbox = RecordingOutbox()
        val runtime = runtime(outbox, Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), Room())

        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()

        assertEquals(listOf("start", "flush"), outbox.asked)
    }

    @Test
    fun `a confirmation is for the call it was given to, through its reconnects and not after its end`() = runTest {
        val room = Room()
        val runtime = runtime(RecordingOutbox(), Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), room, tor = MutableStateFlow(true))

        assertEquals(GroupCallFailure.NOT_CONFIRMED, runtime.start(GROUP_ID, video = false, warned = false))
        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()
        room.emitted.emit(GroupCallMediaEvent.Dropped(GroupCallFailure.UNAVAILABLE))
        advanceTimeBy(2_001)
        assertEquals(listOf(true, true), room.confirmations.map { it() })

        runtime.hangUp()
        assertEquals(listOf(false, false), room.confirmations.map { it() })
        runCurrent()

        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()
        assertEquals(listOf(false, false, true), room.confirmations.map { it() })
    }

    @Test
    fun `a call started without the sheet is never a confirmed one`() = runTest {
        val room = Room()
        val runtime = runtime(RecordingOutbox(), Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), room)

        assertNull(runtime.start(GROUP_ID, video = false, warned = false))
        runCurrent()

        assertEquals(listOf(false), room.confirmations.map { it() })
    }

    @Test
    fun `turning Tor on during a call ends it unless the person confirmed that call`() = runTest {
        for (confirmed in listOf(false, true)) {
            val tor = MutableStateFlow(false)
            val runtime = runtime(RecordingOutbox(), Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), Room(), tor = tor)
            assertNull(runtime.start(GROUP_ID, video = false, warned = confirmed))
            runCurrent()

            tor.value = true
            runCurrent()

            assertEquals("confirmed $confirmed", confirmed, runtime.state.value.isEngaged)
        }
    }

    @Test
    fun `only the strip's peek has the time of a join`() = runTest {
        val patience = mutableListOf<Boolean>()
        val gate = object : Gate(grant) {
            override suspend fun peek(room: String, auth: String, patient: Boolean) = GroupCallPeek(1).also { patience += patient }
        }
        val runtime = runtime(RecordingOutbox(), gate, Room())
        val call = liveCall("0", ageMs = 0)

        runtime.peek(call)
        runtime.peekOnce(call)

        assertEquals(listOf(true, false), patience)
    }

    @Test
    fun `the lower of two calls started at once is joined by itself only where no sheet is needed`() {
        listOf(false to 2, true to 1).forEach { (tor, rooms) ->
            runTest {
                val room = Room()
                val known = MutableStateFlow(emptyList<GroupCall>())
                val lower = GroupCall("00000000", GROUP_ID, MEMBER_DID, GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), Long.MAX_VALUE, Long.MAX_VALUE, null, ownStart = false, joinedAtMs = null)
                whenever(calls.observeFor(GROUP_ID)).thenReturn(known)
                whenever(calls.get(lower.callId)).thenReturn(lower)
                val gate = object : Gate(grant) {
                    override suspend fun peek(room: String, auth: String, patient: Boolean) = GroupCallPeek(1)
                }
                val runtime = runtime(RecordingOutbox(), gate, room, tor = MutableStateFlow(tor))
                assertNull(runtime.start(GROUP_ID, video = false, warned = tor))
                runCurrent()

                known.value = listOf(lower)
                runCurrent()

                assertEquals("Tor: $tor", rooms, room.confirmations.size)
                assertEquals("Tor: $tor", if (tor) GroupCallPhase.ENDED else GroupCallPhase.ACTIVE, runtime.state.value.phase)
            }
        }
    }

    @Test
    fun `no call is entered once the session stopped being usable, while one that is on moves to the lower call`() = runTest {
        var usable = true
        val room = Room()
        val known = MutableStateFlow(emptyList<GroupCall>())
        val lower = GroupCall("00000000", GROUP_ID, MEMBER_DID, GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), Long.MAX_VALUE, Long.MAX_VALUE, null, ownStart = false, joinedAtMs = null)
        whenever(calls.observeFor(GROUP_ID)).thenReturn(known)
        whenever(calls.get(lower.callId)).thenReturn(lower)
        val gate = object : Gate(grant) {
            override suspend fun peek(room: String, auth: String, patient: Boolean) = GroupCallPeek(1)
        }
        val runtime = runtime(RecordingOutbox(), gate, room, usable = { usable })
        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()

        // The app locks, and its close is held back
        usable = false
        known.value = listOf(lower)
        runCurrent()

        assertEquals("the call that was joined goes on", lower.callId, runtime.state.value.callId)
        runtime.hangUp()
        runCurrent()
        assertEquals(GroupCallFailure.UNAVAILABLE, runtime.join(GroupCallJoin(lower.callId, GroupCallOrigin.RING), warned = true))
        assertEquals(GroupCallFailure.UNAVAILABLE, runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()
        assertEquals("no room was opened for either", 2, room.confirmations.size)
    }

    @Test
    fun `a start gives way to the lower call only when someone is in it at the first look or the second, or when its room answers nothing twice`() {
        val unknown = GroupCallPeek(null)
        class Case(val name: String, val answers: List<GroupCallPeek>, val yieldsAt: Long?)
        listOf(
            Case("1", listOf(GroupCallPeek(1)), yieldsAt = 0),
            Case("0, 0", listOf(GroupCallPeek(0), GroupCallPeek(0)), yieldsAt = null),
            Case("0, then 1", listOf(GroupCallPeek(0), GroupCallPeek(1)), yieldsAt = 4_000),
            Case("0, then unknown", listOf(GroupCallPeek(0), unknown), yieldsAt = null),
            Case("not_found", listOf(GroupCallPeek(null, notFound = true)), yieldsAt = null),
            Case("unknown, unknown", listOf(unknown, unknown), yieldsAt = 4_000),
            Case("unknown, then 0", listOf(unknown, GroupCallPeek(0)), yieldsAt = null),
        ).forEach { case ->
            runTest {
                val lower = liveCall("00000", ageMs = 0)
                val known = MutableStateFlow(emptyList<GroupCall>())
                var asked = 0
                val gate = object : Gate(grant) {
                    override suspend fun peek(room: String, auth: String, patient: Boolean) = case.answers[asked++]
                }
                whenever(calls.observeFor(GROUP_ID)).thenReturn(known)
                whenever(calls.get(lower.callId)).thenReturn(lower)
                val runtime = runtime(RecordingOutbox(), gate, Room())
                assertNull(runtime.start(GROUP_ID, video = false))
                runCurrent()
                val began = testScheduler.currentTime

                known.value = listOf(lower)
                var yieldedAt: Long? = null
                for (at in 0L..14_000L step 1_000) {
                    runCurrent()
                    if (yieldedAt == null && runtime.state.value.callId == lower.callId) yieldedAt = testScheduler.currentTime - began
                    // The row changes for another reason meanwhile
                    known.value = listOf(lower, liveCall("fffff", ageMs = at))
                    advanceTimeBy(1_000)
                }

                assertEquals(case.name, case.yieldsAt, yieldedAt)
                assertEquals("${case.name}: never asked again", case.answers.size, asked)
            }
        }
    }

    @Test
    fun `of two lower calls the lowest that is on is followed, however late it answers`() {
        class Case(val name: String, val lowest: List<Int?>, val follows: String, val at: Long)
        listOf(
            Case("the lowest is on", lowest = listOf(1), follows = "00000", at = 2_000),
            Case("the lowest is empty", lowest = listOf(0, 0), follows = "00001", at = 8_000),
            Case("the lowest answers nothing", lowest = listOf(null, null), follows = "00000", at = 8_000),
        ).forEach { case ->
            runTest {
                val lowest = liveCall("00000", ageMs = 0, secret = ByteArray(32) { 1 })
                val lower = liveCall("00001", ageMs = 0, secret = ByteArray(32) { 2 })
                val rows = MutableStateFlow(emptyList<GroupCall>())
                var asked = 0
                val gate = object : Gate(grant) {
                    override suspend fun peek(room: String, auth: String, patient: Boolean): GroupCallPeek {
                        if (room != GroupCallSecrets.room(lowest.secret!!)) return GroupCallPeek(1)
                        delay(2_000)
                        return GroupCallPeek(case.lowest[asked++])
                    }
                }
                whenever(calls.observeFor(GROUP_ID)).thenReturn(rows)
                listOf(lowest, lower).forEach { whenever(calls.get(it.callId)).thenReturn(it) }
                val runtime = runtime(RecordingOutbox(), gate, Room())
                assertNull(runtime.start(GROUP_ID, video = false))
                runCurrent()
                val own = runtime.state.value.callId

                rows.value = listOf(lower, lowest)
                advanceTimeBy(case.at)
                assertEquals("${case.name}: until then", own, runtime.state.value.callId)
                runCurrent()

                assertEquals(case.name, case.follows, runtime.state.value.callId)
            }
        }
    }

    @Test
    fun `a lower call counts as started at the same time only when its row came after our start, whatever the clock says`() {
        class Case(val name: String, val yields: Boolean, val inBaseline: Boolean = false, val clockOffMs: Long = 0, val ownAgeMs: Long = 1_000)
        listOf(
            Case("in the baseline", yields = false, inBaseline = true),
            Case("arrives after, phone clock 5 min fast", yields = true, clockOffMs = 300_000),
            Case("arrives after, phone clock 5 min slow", yields = true, clockOffMs = -300_000),
            Case("arrives after, own call 16 s old", yields = false, ownAgeMs = 16_000),
        ).forEach { case ->
            runTest {
                val lower = liveCall("00000", ageMs = case.clockOffMs)
                val rows = MutableStateFlow(if (case.inBaseline) listOf(lower) else emptyList())
                val gate = object : Gate(grant) {
                    override suspend fun peek(room: String, auth: String, patient: Boolean) = GroupCallPeek(1)
                }
                whenever(calls.observeFor(GROUP_ID)).thenReturn(rows)
                whenever(calls.get(lower.callId)).thenReturn(lower)
                val runtime = runtime(RecordingOutbox(), gate, Room())
                assertNull(runtime.start(GROUP_ID, video = false))
                advanceTimeBy(case.ownAgeMs)

                rows.value = listOf(lower, liveCall("fffff", ageMs = 0))
                runCurrent()

                assertEquals(case.name, case.yields, runtime.state.value.callId == lower.callId)
            }
        }
    }

    @Test
    fun `a linked device with no DID of its own in the group neither starts nor joins a call, and says that it is not ready`() = runTest {
        whenever(calls.get("live")).thenReturn(liveCall("live", ageMs = 0, secret = ByteArray(32) { 1 }))
        val gate: GroupCallGatePort = mock()
        val unready = runtime(RecordingOutbox(), gate, Room(), seats = Seats(own = null))

        assertEquals(GroupCallFailure.NOT_READY, unready.start(GROUP_ID, video = false, warned = true))
        assertEquals(GroupCallFailure.NOT_READY, unready.join(GroupCallJoin("live", GroupCallOrigin.STRIP), warned = true))
        runCurrent()

        verifyNoInteractions(gate)
        assertEquals(GroupCallPhase.IDLE, unready.state.value.phase)
    }

    @Test
    fun `a linked device joins a call under its own DID once its members were asked to know it`() = runTest {
        whenever(calls.get("live")).thenReturn(liveCall("live", ageMs = 0, secret = ByteArray(32) { 1 }))
        val room = Room()
        val introductions: Introductions = mock {
            onBlocking { knownFrom(any(), any()) } doReturn false
            onBlocking { ensureFrom(any(), any(), any()) } doReturn true
        }
        val ready = runtime(RecordingOutbox(), Gate(grant), room, seats = Seats(own = OUR_DEVICE), introductions = introductions)
        assertNull(ready.join(GroupCallJoin("live", GroupCallOrigin.STRIP)))
        verify(introductions).ensureFrom(OUR_DEVICE, GROUP_ID, 3_000L)
        runCurrent()

        assertEquals(GroupCallPhase.ACTIVE, ready.state.value.phase)
        assertEquals(OUR_DEVICE, GroupCallSecrets.memberOf(ByteArray(32) { 1 }, room.ownPid!!, setOf(OUR_DEVICE, OUR_GROUP_DID)))
    }

    @Test
    fun `a linked device's start opens the room with its own DID, and its members are asked to know it before the start leaves`() = runTest {
        val outbox = RecordingOutbox()
        val opened = mutableListOf<String>()
        val gate = object : Gate(grant) {
            override suspend fun open(ourDid: String, room: String, roomAuth: String): GroupCallOpenResult = GroupCallOpenResult.Opened.also { opened += ourDid }
        }
        val introductions: Introductions = mock {
            onBlocking { knownFrom(any(), any()) } doReturn false
            onBlocking { ensureFrom(any(), any(), any()) } doAnswer {
                outbox.asked += "announce"
                true
            }
        }
        val room = Room()
        val runtime = runtime(outbox, gate, room, seats = Seats(own = OUR_DEVICE), introductions = introductions)

        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()

        assertEquals(listOf(OUR_DEVICE), opened)
        assertEquals(listOf("start", "announce", "flush"), outbox.asked)
        verify(introductions).ensureFrom(OUR_DEVICE, GROUP_ID, 3_000L)
        assertEquals(OUR_DEVICE, GroupCallSecrets.memberOf(outbox.start!!.secret, room.ownPid!!, setOf(OUR_DEVICE, OUR_GROUP_DID)))
        runtime.hangUp()
        runCurrent()
    }

    @Test
    fun `a linked device asks for no list where every member knows it`() = runTest {
        whenever(calls.get("live")).thenReturn(liveCall("live", ageMs = 0, secret = ByteArray(32) { 1 }))
        val outbox = RecordingOutbox()
        val introductions: Introductions = mock { onBlocking { knownFrom(any(), any()) } doReturn true }
        val runtime = runtime(outbox, Gate(grant), Room(), seats = Seats(own = OUR_DEVICE), introductions = introductions)

        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()
        assertEquals(listOf("start", "flush"), outbox.asked)
        runtime.hangUp()
        runCurrent()
        assertNull(runtime.join(GroupCallJoin("live", GroupCallOrigin.STRIP), warned = true))
        runCurrent()
        runtime.hangUp()
        runCurrent()

        verify(introductions, never()).ensureFrom(any(), any(), any())
    }

    @Test
    fun `a start that no member can get, with the main device out of reach, ends the call as not ready and is taken back`() = runTest {
        // Whether the start has left already, the members that know this device, how the call is then
        for ((left, knowing, failure) in listOf(
            Triple(false, emptyList(), GroupCallFailure.NOT_READY),
            Triple(true, emptyList(), null),
            // One still owed does not end a call the others can get, whether their sessions are there yet or not
            Triple(false, listOf(MEMBER_DID), null),
        )) {
            whenever(groups.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(MEMBER_DID, MOVED_MEMBER_DID))
            val outbox = RecordingOutbox().apply { startLeft = left }
            val introductions: Introductions = mock {
                onBlocking { knownFrom(any(), any()) } doAnswer { it.getArgument<String>(1) in knowing }
                onBlocking { ensureFrom(any(), any(), any()) } doReturn false
            }
            val runtime = runtime(outbox, Gate(grant), Room(), seats = Seats(own = OUR_DEVICE), introductions = introductions)

            assertNull(runtime.start(GROUP_ID, video = false, warned = true))
            runCurrent()

            assertEquals("$left $knowing", failure, runtime.state.value.failure)
            assertEquals("$left $knowing", failure != null, "end" in outbox.asked)
            runtime.hangUp()
            runCurrent()
        }
    }

    @Test
    fun `a start that never got its room asks for no list, which would reach the members with nothing behind it`() = runTest {
        val refused = object : Gate(grant) {
            override suspend fun open(ourDid: String, room: String, roomAuth: String): GroupCallOpenResult = GroupCallOpenResult.Failed(GroupCallFailure.NEEDS_SUBSCRIPTION)
        }
        val introductions: Introductions = mock()
        val runtime = runtime(RecordingOutbox(), refused, Room(), seats = Seats(own = OUR_DEVICE), introductions = introductions)

        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()

        assertEquals(GroupCallFailure.NEEDS_SUBSCRIPTION, runtime.state.value.failure)
        verifyNoInteractions(introductions)
    }

    @Test
    fun `a call a linked device started names the member whose app cannot hear it`() = runTest {
        val outbox = RecordingOutbox()
        val room = Room()
        val seats = Seats(own = OUR_DEVICE).apply { devices.value = mapOf(OUR_DEVICE to OUR_GROUP_DID) }
        val runtime = runtime(outbox, Gate(grant), room, seats = seats)
        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()

        room.emitted.emit(GroupCallMediaEvent.RemotePresent(GroupCallSecrets.newPid(outbox.start!!.secret, MEMBER_DID), existing = false))
        runCurrent()
        advanceTimeBy(GroupCallRules.OUTDATED_AFTER_MS + 1_000)
        runCurrent()

        assertEquals("Member", runtime.state.value.needsUpdate?.name)
        assertEquals(GroupCallPhase.ACTIVE, runtime.state.value.phase)
        runtime.hangUp()
        runCurrent()
    }

    @Test
    fun `each thing in the way of a start or a join has a reason of its own`() = runTest {
        val live = GroupCall("live", GROUP_ID, MEMBER_DID, GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), 0, 0, null, ownStart = false, joinedAtMs = null)
        val over = GroupCall("over", GROUP_ID, MEMBER_DID, GroupCallMedia.AUDIO, GroupCallStatus.ENDED, null, 0, 0, 1, ownStart = false, joinedAtMs = null)
        whenever(calls.get("live")).thenReturn(live)
        whenever(calls.get("over")).thenReturn(over)
        whenever(groups.getOurGroupDid("left")).thenReturn(null)
        whenever(groups.getOurGroupDid("alone")).thenReturn(OUR_GROUP_DID)
        whenever(groups.getOtherMemberDids("alone")).thenReturn(emptyList())
        val busy = CallEngagement().apply { set(true) }
        val outbox = RecordingOutbox()
        listOf<Triple<GroupCallFailure, GroupCallRuntime, suspend GroupCallRuntime.() -> GroupCallFailure?>>(
            Triple(GroupCallFailure.BUSY, runtime(outbox, engagement = busy)) { start(GROUP_ID, video = false) },
            Triple(GroupCallFailure.BUSY, runtime(outbox, engagement = busy)) { join(GroupCallJoin("live", GroupCallOrigin.STRIP)) },
            Triple(GroupCallFailure.UNAVAILABLE, runtime(outbox)) { start("left", video = false) },
            Triple(GroupCallFailure.UNAVAILABLE, runtime(outbox)) { start("alone", video = false) },
            Triple(GroupCallFailure.NOT_CONFIRMED, runtime(outbox, tor = MutableStateFlow(true))) { start(GROUP_ID, video = false) },
            Triple(GroupCallFailure.NOT_CONFIRMED, runtime(outbox, tor = MutableStateFlow(true))) { join(GroupCallJoin("live", GroupCallOrigin.STRIP)) },
            Triple(GroupCallFailure.GONE, runtime(outbox)) { join(GroupCallJoin("over", GroupCallOrigin.STRIP)) },
            Triple(GroupCallFailure.GONE, runtime(outbox)) { join(GroupCallJoin("unknown", GroupCallOrigin.STRIP)) },
        ).forEachIndexed { row, (expected, runtime, ask) ->
            assertEquals("row $row", expected, runtime.ask())
            assertEquals("row $row", GroupCallPhase.IDLE, runtime.state.value.phase)
        }
    }

    @Test
    fun `a join needs no session with the mediator`() = runTest {
        whenever(control.connection).thenReturn(MutableStateFlow(null))
        whenever(calls.get("live")).thenReturn(GroupCall("live", GROUP_ID, MEMBER_DID, GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), 0, 0, null, ownStart = false, joinedAtMs = null))
        val runtime = runtime(RecordingOutbox(), Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), Room())

        assertNull(runtime.join(GroupCallJoin("live", GroupCallOrigin.STRIP)))
        runCurrent()

        assertEquals(GroupCallPhase.ACTIVE, runtime.state.value.phase)
    }

    @Test
    fun `a call button's tap that joined an empty room starts a call in its place, confirmed as the first, only while the person looks at it`() {
        for ((visible, isLocked) in listOf(true to false, false to false, true to true)) {
            runTest {
                whenever(calls.get("dead")).thenReturn(GroupCall("dead", GROUP_ID, MEMBER_DID, GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), 0, 0, null, ownStart = false, joinedAtMs = null))
                val outbox = RecordingOutbox()
                val room = Room()
                val runtime = runtime(outbox, Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), room, tor = MutableStateFlow(true), locked = isLocked)
                runtime.onScreenVisible(true)
                assertNull(runtime.join(GroupCallJoin("dead", GroupCallOrigin.CALL_BUTTON), warned = true))
                runCurrent()
                runtime.setMuted(true)
                runtime.onScreenVisible(visible)

                advanceTimeBy(GroupCallRules.EMPTY_ROOM_MS + 1_000)
                runCurrent()

                val case = "visible $visible, locked $isLocked"
                if (visible && !isLocked) {
                    assertEquals(case, listOf("end", "flush", "start", "flush"), outbox.asked)
                    assertEquals(case, outbox.start!!.callId, runtime.state.value.callId)
                    assertTrue(case, runtime.state.value.self.muted)
                    assertEquals(case, listOf(false, true), room.confirmations.map { it() })
                } else {
                    assertEquals(case, listOf("end", "flush"), outbox.asked)
                    assertEquals(case, GroupCallFailure.GONE, runtime.state.value.failure)
                }
            }
        }
    }

    @Test
    fun `a call in the place of an empty one is the open call of the group, else a new one, and only one per tap`() {
        class Case(val name: String, val ageMs: Long? = null, val peek: Int? = null, val joins: Boolean = false, val leftIsLive: Boolean = false)
        listOf(
            Case("none"),
            Case("only the call just left", leftIsLive = true),
            Case("N2 from Y, 7 s old, peek unknown", ageMs = 7_000, joins = true),
            Case("N2 with n = 1", ageMs = 40_000, peek = 1, joins = true),
            Case("N2 with n = 0, 40 s old", ageMs = 40_000, peek = 0),
        ).forEach { case ->
            runTest {
                val left = liveCall("0dead", ageMs = 0)
                val other = case.ageMs?.let { liveCall("1other", it) }
                val lower = liveCall("00000", ageMs = 0)
                val known = MutableStateFlow(listOfNotNull(left.takeIf { case.leftIsLive }, other))
                var count = case.peek
                val gate = object : Gate(grant) {
                    override suspend fun peek(room: String, auth: String, patient: Boolean) = GroupCallPeek(count)
                }
                whenever(calls.observeFor(GROUP_ID)).thenReturn(known)
                listOfNotNull(left, other, lower).forEach { whenever(calls.get(it.callId)).thenReturn(it) }
                val outbox = RecordingOutbox()
                val runtime = runtime(outbox, gate, Room())
                runtime.onScreenVisible(true)
                assertNull(runtime.join(GroupCallJoin(left.callId, GroupCallOrigin.CALL_BUTTON), warned = true))
                runCurrent()
                runtime.setMuted(true)

                advanceTimeBy(GroupCallRules.EMPTY_ROOM_MS + 1_000)
                runCurrent()

                assertEquals(case.name, GroupCallPhase.ACTIVE, runtime.state.value.phase)
                assertEquals(case.name, if (case.joins) other!!.callId else outbox.start!!.callId, runtime.state.value.callId)
                assertEquals("${case.name}: the group is rung", if (case.joins) 0 else 1, outbox.asked.count { it == "start" })
                assertTrue(case.name, runtime.state.value.self.muted)

                if (case.joins) {
                    advanceTimeBy(GroupCallRules.EMPTY_ROOM_MS + 1_000)
                    runCurrent()
                    assertEquals("joined N2 by replacement, alone 8 s", GroupCallFailure.GONE, runtime.state.value.failure)
                    assertFalse("joined N2 by replacement, alone 8 s", "start" in outbox.asked)
                } else {
                    count = 1
                    known.value += lower
                    runCurrent()
                    assertEquals("both people replace in the same second", lower.callId, runtime.state.value.callId)
                }
            }
        }
    }

    @Test
    fun `hanging up while the open calls are asked ends everything`() = runTest {
        val answer = CompletableDeferred<GroupCallPeek>()
        val gate = object : Gate(grant) {
            override suspend fun peek(room: String, auth: String, patient: Boolean) = answer.await()
        }
        val left = liveCall("0dead", ageMs = 0)
        whenever(calls.observeFor(GROUP_ID)).thenReturn(flowOf(listOf(left, liveCall("1other", ageMs = 0))))
        whenever(calls.get(left.callId)).thenReturn(left)
        val outbox = RecordingOutbox()
        val runtime = runtime(outbox, gate, Room())
        runtime.onScreenVisible(true)
        assertNull(runtime.join(GroupCallJoin(left.callId, GroupCallOrigin.CALL_BUTTON)))
        advanceTimeBy(GroupCallRules.EMPTY_ROOM_MS + 1_000)
        runCurrent()
        assertEquals(GroupCallPhase.JOINING, runtime.state.value.phase)

        runtime.hangUp()
        answer.complete(GroupCallPeek(1))
        runCurrent()

        assertFalse(runtime.state.value.isEngaged)
        assertEquals(null, runtime.state.value.failure)
        assertEquals(listOf("end", "flush"), outbox.asked)
    }

    @Test
    fun `a call that cannot be written down still closes its room, and the next one works`() = runTest {
        val outbox = RecordingOutbox()
        val room = Room()
        val runtime = runtime(outbox, Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), room)
        outbox.closed = true
        assertNull(runtime.start(GROUP_ID, video = false))
        runCurrent()
        assertEquals("nobody was told of it", GroupCallPhase.ENDED, runtime.state.value.phase)
        assertFalse(room.isOpen)

        outbox.closed = false
        assertNull(runtime.start(GROUP_ID, video = false))
        runCurrent()

        assertEquals(GroupCallPhase.ACTIVE, runtime.state.value.phase)
        assertTrue(room.isOpen)
    }

    @Test
    fun `a call that begins before the last one was cleared away keeps its room`() = runTest {
        val gate = HoldingGate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60))
        val room = Room()
        val runtime = runtime(RecordingOutbox(), gate, room)
        assertNull(runtime.start(GROUP_ID, video = false))
        runCurrent()

        // Nothing of the end runs before the next start
        runtime.hangUp()
        assertNull(runtime.start(GROUP_ID, video = false))
        runCurrent()

        assertEquals(GroupCallPhase.ACTIVE, runtime.state.value.phase)
        assertTrue(room.isOpen)
        assertEquals("the first call gave its room back", 1, gate.held)
    }

    @Test
    fun `joining a call another member started is told to the other devices, the first time alone`() {
        listOf(null to 1, 1L to 0).forEach { (joinedAtMs, expected) ->
            runTest(UnconfinedTestDispatcher()) {
                val call = with(liveCall("call", ageMs = 3_000)) { GroupCall(callId, groupId, starterDid, media, status, secret, startedAtMs, receivedAtMs, endedAtMs, ownStart = false, joinedAtMs = joinedAtMs) }
                whenever(calls.get(call.callId)).thenReturn(call)
                val told = mutableListOf<Triple<String, CallHandledHow, Boolean>>()
                val handled = object : CallHandledSync by CallHandledSync.None {
                    override suspend fun group(groupId: String, callId: String, how: CallHandledHow, ageMs: Long) {
                        told += Triple(callId, how, ageMs >= 3_000)
                    }
                }
                val runtime = runtime(RecordingOutbox(), Gate(grant), Room(), handled = handled)

                assertNull(runtime.join(GroupCallJoin(call.callId, GroupCallOrigin.RING), warned = true))
                runCurrent()

                assertEquals("joined before: $joinedAtMs", List(expected) { Triple("call", CallHandledHow.JOINED, true) }, told)
            }
        }
    }

    @Test
    fun `a room that does not connect at first is entered once, under another pseudonym, and its route is held from before the first request`() = runTest(UnconfinedTestDispatcher()) {
        val pids = mutableListOf<String>()
        val heldAtJoin = mutableListOf<Int>()
        val gate = object : HoldingGate(grant) {
            override suspend fun join(room: String, auth: String, pid: String, failed: Int): GroupCallJoinResult {
                pids += pid
                heldAtJoin += held
                return super.join(room, auth, pid, failed)
            }
        }
        val room = Room().apply { failures = 1 }
        val call = liveCall("call", ageMs = 0)
        whenever(calls.get(call.callId)).thenReturn(call)
        val runtime = runtime(RecordingOutbox(), gate, room)
        DiagLog.drain()

        assertNull(runtime.join(GroupCallJoin(call.callId, GroupCallOrigin.RING), warned = true))
        assertEquals(GroupCallPhase.JOINING, runtime.state.value.phase)
        advanceTimeBy(2_001)

        assertEquals(GroupCallPhase.ACTIVE, runtime.state.value.phase)
        assertEquals(2, pids.toSet().size)
        assertEquals(pids.last(), room.ownPid)
        assertEquals(listOf(1, 1), heldAtJoin)
        verify(calls, times(1)).markJoined(eq(call.callId), any())
        assertEquals(listOf(DiagGroupJoin.MEDIA), DiagLog.drain().first.filter { it.code == DiagCode.CALL_SETUP }.map { it.fields.first().value.toInt() })
    }

    @Test
    fun `the requests that failed are counted for one call, and from its last seat`() = runTest {
        val counts = mutableListOf<Int>()
        var up = false
        val gate = object : Gate(grant) {
            override suspend fun join(room: String, auth: String, pid: String, failed: Int): GroupCallJoinResult {
                counts += failed
                return if (up) super.join(room, auth, pid, failed) else GroupCallJoinResult.Failed(GroupCallFailure.UNAVAILABLE)
            }
        }
        val room = Room()
        val runtime = runtime(RecordingOutbox(), gate, room)
        assertNull(runtime.start(GROUP_ID, video = false))
        advanceTimeBy(4_001)
        runtime.hangUp()
        runCurrent()
        assertNull(runtime.start(GROUP_ID, video = false))
        runCurrent()
        up = true
        advanceTimeBy(2_001)
        room.emitted.emit(GroupCallMediaEvent.Dropped(GroupCallFailure.UNAVAILABLE))
        advanceTimeBy(4_001)

        assertEquals(listOf(0, 1, 2, 0, 1, 0), counts)
    }

    @Test
    fun `hanging up while the seat is asked for frees the phone and drops the request`() = runTest {
        var dropped = false
        val gate = object : Gate(null) {
            override suspend fun join(room: String, auth: String, pid: String, failed: Int): GroupCallJoinResult = try {
                awaitCancellation()
            } finally {
                dropped = true
            }
        }
        val engagement = CallEngagement()
        val runtime = runtime(RecordingOutbox(), gate, Room(), engagement = engagement)
        assertNull(runtime.start(GROUP_ID, video = false))
        runCurrent()
        assertTrue(engagement.groupEngaged)

        runtime.hangUp()
        runCurrent()

        assertFalse(engagement.groupEngaged)
        assertTrue(dropped)
    }

    /** A room whose connects last until they are given up, and [stuck] ones even longer, as inside a native call. */
    private class SlowRoom(private val stuck: Boolean) : GroupCallMediaPort by mock() {
        val steps = mutableListOf<String>()
        override val events = MutableSharedFlow<GroupCallMediaEvent>()
        override val frameKeys: GroupCallFrameKeys = mock()

        override suspend fun connect(grant: GroupCallGrant, pid: String, ratchetSalt: ByteArray, confirmed: () -> Boolean) {
            steps += "connect"
            try {
                if (stuck) withContext(NonCancellable) { delay(60_000) } else awaitCancellation()
            } finally {
                steps += "given up"
            }
        }

        override suspend fun disconnect() {
            steps += "disconnect"
        }
    }

    @Test
    fun `hanging up while the room connects gives the connect up first, and does not wait for one that is stuck`() {
        for ((stuck, steps) in listOf(false to listOf("connect", "given up", "disconnect", "connect"), true to listOf("connect", "disconnect", "connect"))) {
            runTest {
                val room = SlowRoom(stuck)
                val runtime = runtime(RecordingOutbox(), Gate(grant), room)
                assertNull(runtime.start(GROUP_ID, video = false))
                runCurrent()

                runtime.hangUp()
                advanceTimeBy(5_000)
                assertNull(runtime.start(GROUP_ID, video = false))
                runCurrent()

                assertEquals("stuck: $stuck", steps, room.steps)
            }
        }
    }

    @Test
    fun `the end of a call its starter leaves alone is sent at once, so an online member's ring stops`() = runTest {
        val outbox = RecordingOutbox()
        val runtime = runtime(outbox, Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), Room())
        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()
        outbox.asked.clear()

        runtime.hangUp()
        runCurrent()

        assertEquals(listOf("end", "flush"), outbox.asked)
    }

    @Test
    fun `our own seat of a try before stands for nobody in the room`() {
        val told = mapOf<String, suspend Room.() -> Unit>(
            "there before us" to { emitted.emit(GroupCallMediaEvent.RemotePresent(pids.first(), existing = true)) },
            "its keys are missing" to { emitted.emit(GroupCallMediaEvent.FrameFailure(pids.first(), failing = true)) },
            "found when the room came back" to {
                inRoom = setOf(pids.first())
                emitted.emit(GroupCallMediaEvent.Reconnecting)
                emitted.emit(GroupCallMediaEvent.Reconnected)
            },
        )
        for ((case, tell) in told) {
            runTest {
                val outbox = RecordingOutbox()
                val room = Room().apply { failures = 1 }
                val runtime = runtime(outbox, Gate(grant), room)
                assertNull(runtime.start(GROUP_ID, video = false))
                advanceTimeBy(2_001)

                room.tell()
                advanceTimeBy(5_000)
                runtime.hangUp()
                runCurrent()

                assertEquals(case, emptyList<String>(), room.sent.map { it.first })
                assertTrue("$case: we were alone, so the call ends for all", "end" in outbox.asked)
            }
        }
    }

    @Test
    fun `a start whose room never connected is announced to nobody`() = runTest {
        val outbox = RecordingOutbox()
        val runtime = runtime(outbox)

        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()
        runtime.hangUp()
        runCurrent()

        assertEquals(emptyList<String>(), outbox.asked)
    }

    @Test
    fun `a joiner is sent a need and shown once its key came, whether before it showed or after`() {
        // null: no key comes
        listOf(true, false, null).forEach { keyBeforePresent ->
            runTest {
                val outbox = RecordingOutbox()
                val room = Room()
                val runtime = runtime(outbox, Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), room)
                assertNull(runtime.start(GROUP_ID, video = false, warned = true))
                runCurrent()
                val start = outbox.start!!
                val joiner = GroupCallSecrets.newPid(start.secret, MEMBER_DID)
                val key = JSONObject().put("t", "key").put("call", start.callId).put("pid", joiner).put("i", 0)
                    .put("k", Base64.getEncoder().encodeToString(ByteArray(32))).toString().toByteArray()
                val present = GroupCallMediaEvent.RemotePresent(joiner, existing = false)
                val keyed = GroupCallMediaEvent.Data(joiner, packetFrom(joiner, room.ownPid!!, start.secret, key))

                when (keyBeforePresent) {
                    true -> listOf(keyed, present)
                    false -> listOf(present, keyed)
                    null -> listOf(present)
                }.forEach { room.emitted.emit(it) }
                runCurrent()
                advanceTimeBy(3_001)

                val sent = room.kindsSentTo(joiner, start.secret)
                assertTrue("key before: $keyBeforePresent", "need" in sent)
                assertEquals("key before: $keyBeforePresent", if (keyBeforePresent == null) 0 else 1, runtime.state.value.participants.size)
                assertEquals("key before: $keyBeforePresent", keyBeforePresent != null, "key" in sent)
                runtime.hangUp()
                runCurrent()
            }
        }
    }

    @Test
    fun `a member we meet in the room that no roster member owns is shown nothing and sent only a cover`() = runTest {
        val outbox = RecordingOutbox()
        val room = Room()
        val runtime = runtime(outbox, Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), room)
        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()
        val start = outbox.start!!

        room.emitted.emit(GroupCallMediaEvent.RemotePresent("0123456789abcdef0123456789abcdef", existing = true))
        runCurrent()

        assertEquals(listOf("cover"), room.kindsSentTo("0123456789abcdef0123456789abcdef", start.secret))
        assertTrue(runtime.state.value.participants.isEmpty())
    }

    @Test
    fun `a call ends and tells nobody when we are no longer in the group`() = runTest {
        val outbox = RecordingOutbox()
        val room = Room()
        val members = MutableSharedFlow<List<GroupMember>>(replay = 1).apply { tryEmit(listOf(GroupMember("Member", MEMBER_DID), GroupMember("Us", OUR_GROUP_DID))) }
        whenever(groups.getGroupMembers(any())).thenReturn(members)
        val runtime = runtime(outbox, Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), room)
        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()

        members.emit(listOf(GroupMember("Member", MEMBER_DID)))
        runCurrent()

        assertEquals(GroupCallPhase.ENDED, runtime.state.value.phase)
        assertEquals(listOf("start", "flush"), outbox.asked)
    }

    @Test
    fun `the session is held from a call's start until its end was written down and tried once, five seconds at most`() {
        class Case(val name: String, val withOthers: Boolean = false, val hangs: Boolean = false, val asked: List<String>, val releasedAt: Long, val cancelsTake: Long = 0)
        listOf(
            Case("hang up alone", asked = listOf("end", "flush"), releasedAt = 2_000),
            Case("hang up with others in the room", withOthers = true, asked = emptyList(), releasedAt = 0),
            Case("the ring's cancels go last", asked = listOf("end", "flush"), releasedAt = 4_000, cancelsTake = 2_000),
            Case("flush hangs", hangs = true, asked = listOf("end", "flush"), releasedAt = 5_000),
        ).forEach { case ->
            runTest {
                val outbox = RecordingOutbox()
                val room = Room()
                val engagement = CallEngagement()
                val rings: GroupRingSender = mock { onBlocking { awaitCancels(any()) } doSuspendableAnswer { delay(case.cancelsTake) } }
                val runtime = runtime(outbox, Gate(grant), room, engagement = engagement, rings = rings)
                assertNull(runtime.start(GROUP_ID, video = false))
                runCurrent()
                if (case.withOthers) room.emitted.emit(GroupCallMediaEvent.RemotePresent("0123456789abcdef0123456789abcdef", existing = true))
                runCurrent()
                assertTrue(case.name, engagement.holdsSession.value)
                outbox.asked.clear()
                outbox.flushing = CompletableDeferred()

                runtime.hangUp()
                var releasedAt: Long? = null
                for (at in 0L..8_000L step 1_000) {
                    if (at == 2_000L && !case.hangs) outbox.flushing!!.complete(Unit)
                    runCurrent()
                    assertFalse("${case.name}: the device is free at once", engagement.isCallEngaged.value)
                    if (releasedAt == null && !engagement.holdsSession.value) releasedAt = at
                    advanceTimeBy(1_000)
                }

                assertEquals(case.name, case.asked, outbox.asked)
                assertEquals(case.name, case.releasedAt, releasedAt)
                assertFalse(case.name, room.isOpen)
            }
        }
    }

    @Test
    fun `a call this device leaves or loses ends the system call and the engagement`() {
        listOf("hang up alone", "hang up with someone in the call", "media lost").forEach { edge ->
            runTest {
                val outbox = RecordingOutbox()
                val room = Room()
                val system: CallSystem = mock { on { audio } doReturn emptyFlow() }
                val engagement = CallEngagement()
                val runtime = runtime(outbox, Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), room, system, engagement)
                assertNull(runtime.start(GROUP_ID, video = false, warned = true))
                runCurrent()
                assertTrue(edge, engagement.groupEngaged)

                when (edge) {
                    "hang up alone" -> runtime.hangUp()
                    "hang up with someone in the call" -> {
                        val start = outbox.start!!
                        val other = GroupCallSecrets.newPid(start.secret, MEMBER_DID)
                        val key = JSONObject().put("t", "key").put("call", start.callId).put("pid", other).put("i", 0)
                            .put("k", Base64.getEncoder().encodeToString(ByteArray(32))).toString().toByteArray()
                        room.emitted.emit(GroupCallMediaEvent.RemotePresent(other, existing = true))
                        room.emitted.emit(GroupCallMediaEvent.Data(other, packetFrom(other, room.ownPid!!, start.secret, key)))
                        runCurrent()
                        runtime.hangUp()
                    }
                    else -> room.emitted.emit(GroupCallMediaEvent.Dropped(GroupCallFailure.MEDIA))
                }
                runCurrent()

                inOrder(system) {
                    verify(system, atLeastOnce()).followGroup(anyOrNull(), any(), any())
                    verify(system, atLeastOnce()).endGroup()
                }
                assertFalse(edge, engagement.groupEngaged)
                assertEquals("$edge: joinable a while after we left", edge == "hang up with someone in the call", sightings.leftLiveAt(outbox.start!!.callId) != null)
            }
        }
    }

    @Test
    fun `a leaver's key is dropped and a key of it still on its way is not set again`() = runTest {
        val outbox = RecordingOutbox()
        val room = Room()
        runtime(outbox, Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)), room).start(GROUP_ID, video = false, warned = true)
        runCurrent()
        val start = outbox.start!!
        val other = GroupCallSecrets.newPid(start.secret, MEMBER_DID)
        fun keyed() = GroupCallMediaEvent.Data(
            other,
            packetFrom(
                other,
                room.ownPid!!,
                start.secret,
                JSONObject().put("t", "key").put("call", start.callId).put("pid", other).put("i", 0).put("k", Base64.getEncoder().encodeToString(ByteArray(32))).toString().toByteArray(),
            ),
        )
        room.emitted.emit(GroupCallMediaEvent.RemotePresent(other, existing = true))
        room.emitted.emit(keyed())
        runCurrent()
        assertTrue(other in room.keys)

        room.emitted.emit(GroupCallMediaEvent.RemoteLeft(other))
        room.emitted.emit(keyed())
        runCurrent()

        assertFalse(other in room.keys)
    }

    @Test
    fun `the call holds its room from the start until it ends, and gives it back once`() = runTest {
        val holds = mutableListOf<String>()
        val gate = object : GroupCallGatePort by Gate(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60)) {
            override fun hold(room: String) {
                holds += "hold"
            }

            override fun release(room: String) {
                holds += "release"
            }
        }
        val runtime = runtime(RecordingOutbox(), gate, Room())

        assertNull(runtime.start(GROUP_ID, video = false, warned = true))
        runCurrent()
        runtime.hangUp()
        runCurrent()
        runtime.dismiss()
        runCurrent()

        assertEquals(listOf("hold", "release"), holds)
    }

    /** A join of a call in the group, its room connected, with what comes to it from the room. */
    private inner class Joined(val scope: TestScope, seats: GroupCallSeats, val outbox: RecordingOutbox = RecordingOutbox()) {
        val secret = ByteArray(32) { 1 }
        val room = Room()
        val runtime: GroupCallRuntime

        init {
            val call = liveCall("live", ageMs = 0, secret = secret)
            runBlocking { whenever(calls.get("live")).thenReturn(call) }
            runtime = scope.runtime(outbox, Gate(grant), room, seats = seats)
        }

        suspend fun join(): Joined {
            assertNull(runtime.join(GroupCallJoin("live", GroupCallOrigin.STRIP)))
            scope.runCurrent()
            return this
        }

        /** A participant under [did] appears, and was there before us when [existing]. */
        suspend fun appears(did: String, existing: Boolean = true): String = GroupCallSecrets.newPid(secret, did).also {
            room.emitted.emit(GroupCallMediaEvent.RemotePresent(it, existing))
            scope.runCurrent()
        }

        suspend fun leaves(pid: String) {
            room.emitted.emit(GroupCallMediaEvent.RemoteLeft(pid))
            scope.runCurrent()
        }

        suspend fun sends(pid: String, type: String = "key", root: String? = null) {
            val message = JSONObject().put("t", type).put("call", "live").put("pid", pid).put("i", 0)
            if (type == "key") message.put("k", java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 7 }))
            root?.let { message.put("root", it) }
            room.emitted.emit(GroupCallMediaEvent.Data(pid, packetFrom(pid, room.ownPid!!, secret, message.toString().toByteArray())))
            scope.runCurrent()
        }

        suspend fun says(event: GroupCallMediaEvent) {
            room.emitted.emit(event)
            scope.runCurrent()
        }

        fun kinds(pid: String) = room.kindsSentTo(pid, secret)

        fun pass(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }
    }

    @Test
    fun `a member's linked device is shown as the member beside the main one, keyed, and leaves with the list that drops it`() = runTest {
        val seats = Seats().apply { devices.value = mapOf(MEMBER_DEVICE to MEMBER_DID) }
        val call = Joined(this, seats).join()
        val phone = call.appears(MEMBER_DID)
        val desktop = call.appears(MEMBER_DEVICE)
        call.sends(phone)
        call.sends(desktop, root = MEMBER_DID)
        call.pass(1_000)

        assertEquals(listOf(MEMBER_DID to "Member", MEMBER_DID to "Member"), call.runtime.state.value.participants.map { it.memberDid to it.name })
        assertEquals(listOf("need", "key"), call.kinds(desktop))

        seats.devices.value = emptyMap()
        call.pass(GroupCallKeyPlan.LEAVE_BATCH_MS + 1_000)

        assertEquals(listOf(phone), call.runtime.state.value.participants.map { it.pid })
        assertFalse(desktop in call.room.keys)
        assertEquals("a fresh key for who stays", listOf("need", "key", "key"), call.kinds(phone))
        assertEquals("and none for the removed device", listOf("need", "key"), call.kinds(desktop).filter { it != "cover" })
    }

    @Test
    fun `a new identity key of a member drops what its seats held and looks at them again`() = runTest {
        val seats = Seats().apply { keys.value = mapOf(MEMBER_DID to "before") }
        val call = Joined(this, seats).join()
        val phone = call.appears(MEMBER_DID)
        call.sends(phone)
        call.pass(1_000)
        val sentBefore = call.kinds(phone).size

        seats.keys.value = mapOf(MEMBER_DID to "after")
        call.pass(GroupCallKeyPlan.LEAVE_BATCH_MS + 1_000)

        assertEquals(emptyList<GroupCallParticipant>(), call.runtime.state.value.participants)
        assertFalse(phone in call.room.keys)
        assertTrue("asked again, not given our key", call.kinds(phone).drop(sentBefore).let { it.isNotEmpty() && "key" !in it })
    }

    @Test
    fun `a device of our own gets cover only and is shown nowhere, and the hang-up of one never ends the call of the other`() {
        for ((mine, other) in listOf(OUR_GROUP_DID to OUR_DEVICE, OUR_DEVICE to OUR_GROUP_DID)) {
            runTest {
                val seats = Seats(own = mine).apply { devices.value = mapOf(OUR_DEVICE to OUR_GROUP_DID) }
                val call = Joined(this, seats).join()
                val sibling = call.appears(other)
                call.sends(sibling, type = "need", root = OUR_GROUP_DID.takeIf { other == OUR_DEVICE })
                call.pass(GroupCallRules.EMPTY_ROOM_JOIN_MS + 1_000)

                assertEquals(mine, GroupCallPhase.ACTIVE, call.runtime.state.value.phase)
                assertEquals(mine, emptyList<GroupCallParticipant>(), call.runtime.state.value.participants)
                assertEquals(mine, listOf("cover", "cover"), call.kinds(sibling))
                assertFalse(mine, sibling in call.room.keys)

                call.runtime.hangUp()
                runCurrent()

                assertEquals(mine, emptyList<String>(), call.outbox.asked)
            }
        }
    }

    @Test
    fun `a linked device's call goes on under the group's new DID of the account when that moved during it`() = runTest {
        val member = GroupMember("Member", MEMBER_DID)
        val members = MutableSharedFlow<List<GroupMember>>(replay = 1).apply { tryEmit(listOf(member, GroupMember("Us", OUR_GROUP_DID))) }
        whenever(groups.getGroupMembers(any())).thenReturn(members)
        val seats = Seats(own = OUR_DEVICE)
        val call = Joined(this, seats).join()
        // A level raised since would refuse a join from this seat: the call that is on goes on all the same
        seats.isRefused = true

        whenever(groups.getOurGroupDid(GROUP_ID)).thenReturn(MOVED_GROUP_DID)
        members.emit(listOf(member, GroupMember("Us", MOVED_GROUP_DID)))
        runCurrent()
        val joiner = call.appears(MEMBER_DID, existing = false)
        call.sends(joiner, type = "need")

        assertEquals(GroupCallPhase.ACTIVE, call.runtime.state.value.phase)
        assertEquals(setOf(MOVED_GROUP_DID), call.room.rootsSentTo(joiner, call.secret))
        call.runtime.hangUp()
        runCurrent()
    }

    @Test
    fun `a seat a member's move left in no list for one step is shown again at the next, and proves itself anew`() = runTest {
        val us = GroupMember("Us", OUR_GROUP_DID)
        val members = MutableSharedFlow<List<GroupMember>>(replay = 1).apply { tryEmit(listOf(GroupMember("Member", MEMBER_DID), us)) }
        whenever(groups.getGroupMembers(any())).thenReturn(members)
        val seats = Seats().apply { devices.value = mapOf(MEMBER_DEVICE to MEMBER_DID) }
        val call = Joined(this, seats).join()
        val desktop = call.appears(MEMBER_DEVICE)
        call.sends(desktop, root = MEMBER_DID)

        // The member row first, the device rows after it
        members.emit(listOf(GroupMember("Member", MOVED_MEMBER_DID), us))
        runCurrent()
        assertEquals(emptyList<String>(), call.runtime.state.value.participants.map { it.pid })
        seats.devices.value = mapOf(MEMBER_DEVICE to MOVED_MEMBER_DID)
        runCurrent()

        assertEquals("not shown on what it proved before", emptyList<String>(), call.runtime.state.value.participants.map { it.pid })
        assertFalse("nor heard", desktop in call.room.keys)
        call.sends(desktop, root = MOVED_MEMBER_DID)
        call.pass(1_000)
        assertEquals(listOf(desktop), call.runtime.state.value.participants.map { it.pid })
        assertTrue(desktop in call.room.keys)
        call.runtime.hangUp()
        runCurrent()
    }

    @Test
    fun `a set read before our root moved again is waited out, and a removal still ends the call`() = runTest {
        val member = GroupMember("Member", MEMBER_DID)
        var stored = listOf(member, GroupMember("Us", OUR_GROUP_DID))
        val updates = MutableSharedFlow<List<GroupMember>>()
        whenever(groups.getGroupMembers(any())).thenAnswer {
            flow {
                emit(stored)
                emitAll(updates)
            }
        }
        val call = Joined(this, Seats(own = OUR_DEVICE)).join()

        // Two moves, the set of the first read when the second is already stored
        stored = listOf(member, GroupMember("Us", MOVED_GROUP_DID))
        whenever(groups.getOurGroupDid(GROUP_ID)).thenReturn(MOVED_GROUP_DID)
        updates.emit(listOf(member, GroupMember("Us", "did:peer:2.Ez6LSourFirstMove")))
        runCurrent()
        assertEquals(GroupCallPhase.ACTIVE, call.runtime.state.value.phase)

        stored = listOf(member)
        updates.emit(stored)
        runCurrent()
        assertEquals(GroupCallPhase.ENDED, call.runtime.state.value.phase)
    }

    @Test
    fun `a seat left under our own DID is nobody, so the last one out ends the call`() = runTest {
        val call = Joined(this, Seats()).join()
        val ghost = call.appears(OUR_GROUP_DID)

        call.runtime.hangUp()
        runCurrent()

        assertEquals(listOf("cover"), call.kinds(ghost))
        assertEquals(listOf("end", "flush"), call.outbox.asked)
    }

    @Test
    fun `a session made in the room is released only once the call is left, and the next call keeps it held`() = runTest {
        val call = Joined(this, Seats()).join()
        call.sends(call.appears(MEMBER_DID))
        call.pass(5_000)
        assertEquals(0, released)

        call.runtime.hangUp()
        runCurrent()

        assertEquals(1, released)
        val before = kept

        call.join()

        assertEquals(before + 1, kept)
    }

    @Test
    fun `what a seat said of its microphone, camera and screen is shown once it is mapped, and kept when it is looked at again`() = runTest {
        val seats = Seats().apply { keys.value = mapOf(MEMBER_DID to "before") }
        val call = Joined(this, seats).join()
        fun shown() = call.runtime.state.value.participants.map { Triple(it.muted, it.camera, call.runtime.state.value.screenSharer == it.pid) }
        val desktop = call.appears(MEMBER_DEVICE)
        call.says(GroupCallMediaEvent.RemoteState(desktop, muted = true, camera = null))
        call.says(GroupCallMediaEvent.RemoteState(desktop, muted = null, camera = true))
        call.says(GroupCallMediaEvent.RemoteScreen(desktop, sharing = true))

        seats.devices.value = mapOf(MEMBER_DEVICE to MEMBER_DID)
        runCurrent()
        call.sends(desktop, root = MEMBER_DID)

        assertEquals("mapped late", listOf(Triple(true, true, true)), shown())

        seats.keys.value = mapOf(MEMBER_DID to "after")
        runCurrent()
        call.sends(desktop, root = MEMBER_DID)

        assertEquals("looked at again", listOf(Triple(true, true, true)), shown())

        call.leaves(desktop)
        call.appears(MEMBER_DEVICE).let { call.sends(it, root = MEMBER_DID) }

        assertEquals("a seat that left takes it along", listOf(Triple(false, false, false)), shown())
    }

    @Test
    fun `an ask a linked device sent to a member's main device and got no answer to is what says the member has to update`() {
        class Case(val name: String, val own: String, val asked: String, val line: String?)
        listOf(
            Case("a linked device asks the main device", OUR_DEVICE, MEMBER_DID, "Member"),
            Case("a linked device asks another device of the member", OUR_DEVICE, MEMBER_DEVICE, null),
            Case("the main device asks", OUR_GROUP_DID, MEMBER_DID, null),
        ).forEach { case ->
            runTest {
                val seats = Seats(own = case.own).apply { devices.value = mapOf(MEMBER_DEVICE to MEMBER_DID, OUR_DEVICE to OUR_GROUP_DID) }
                val call = Joined(this, seats).join()
                call.appears(case.asked)
                call.pass(GroupCallRules.OUTDATED_AFTER_MS + 1_000)

                assertEquals(case.name, case.line, call.runtime.state.value.needsUpdate?.name)
                assertEquals(case.name, case.line != null, call.runtime.state.value.phase == GroupCallPhase.ACTIVE)
                call.runtime.hangUp()
                runCurrent()
            }
        }
    }

    @Test
    fun `a member who was asked and then left the group or has a new key is no longer named as having to update`() {
        class Case(val name: String, val change: (MutableStateFlow<List<GroupMember>>, Seats) -> Unit)
        listOf(
            Case("left the group") { members, _ -> members.value = members.value.filterNot { it.groupDid == MEMBER_DID } },
            Case("a new identity key, so asked anew") { _, seats -> seats.keys.value = mapOf(MEMBER_DID to "after") },
        ).forEach { case ->
            runTest {
                val members = MutableStateFlow(listOf(GroupMember("Member", MEMBER_DID), GroupMember("Us", OUR_GROUP_DID)))
                whenever(groups.getGroupMembers(any())).thenReturn(members)
                val seats = Seats(own = OUR_DEVICE).apply {
                    devices.value = mapOf(OUR_DEVICE to OUR_GROUP_DID)
                    keys.value = mapOf(MEMBER_DID to "before")
                }
                val call = Joined(this, seats).join()
                call.appears(MEMBER_DID)
                call.pass(GroupCallRules.OUTDATED_AFTER_MS + 1_000)
                assertEquals(case.name, "Member", call.runtime.state.value.needsUpdate?.name)

                case.change(members, seats)
                call.pass(GroupCallKeyPlan.LEAVE_BATCH_MS + 1_000)

                assertNull(case.name, call.runtime.state.value.needsUpdate)
                call.runtime.hangUp()
                runCurrent()
            }
        }
    }

    @Test
    fun `the sheet is asked for by the DID the device sits under, and for one that cannot be told from a mailbox`() = runTest {
        class Case(val name: String, val mailbox: String?, val unknown: String?, val warned: Boolean)
        for (case in listOf(Case("the seat is a mailbox", OUR_DEVICE, null, true), Case("the root is, which the seat is not", OUR_GROUP_DID, null, false), Case("the seat cannot be told", null, OUR_DEVICE, true))) {
            val runtime = runtime(RecordingOutbox(), seats = Seats(own = OUR_DEVICE), mailbox = case.mailbox, unknown = case.unknown)

            assertEquals(case.name, case.warned, runtime.needsWarning(GROUP_ID))
        }
    }
}
