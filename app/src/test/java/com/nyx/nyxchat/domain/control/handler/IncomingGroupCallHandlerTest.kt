package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.gcall.GroupCallCodec
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallEnd
import com.nyx.nyxchat.domain.gcall.GroupCallEndCheck
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallParticipant
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.gcall.GroupCallStart
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.gcall.GroupRingKey
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingGroupCallHandlerTest {

    private companion object {
        const val GROUP = "g1"
        const val MEMBER = "did:peer:2.member"
        const val OUR = "did:peer:2.us"
        const val CALL = "3f2b8c1e-5a7d-4c9e-9b1a-0d4e6f8a2c10"
        const val NOW = 1_800_000_000_000L
    }

    private val secret = ByteArray(32) { it.toByte() }
    private val known = mutableMapOf<String, GroupCall>()
    private val ended = mutableListOf<String>()
    private val announced = mutableListOf<String>()
    private val unrung = mutableListOf<String>()
    private val ringKeys = mutableMapOf<String, Pair<Long, String>>()
    private val sender: ControlFrameSender = mock()

    private val calls = object : GroupCallRepository {
        override suspend fun record(start: GroupCallStart, starterDid: String, receivedAtMs: Long, startedAtMs: Long, ownStart: Boolean): GroupCall? {
            if (start.callId in known) return null
            return GroupCall(start.callId, start.groupId, starterDid, start.media, GroupCallStatus.LIVE, start.secret, startedAtMs, receivedAtMs, null, ownStart, null).also { known[start.callId] = it }
        }

        override suspend fun get(callId: String) = known[callId]

        override suspend fun hasLaterLive(groupId: String, callId: String, sinceMs: Long) = false

        override fun observeFor(groupId: String): Flow<List<GroupCall>> = emptyFlow()

        override suspend fun end(callId: String, atMs: Long) {
            ended += callId
        }

        override suspend fun markJoined(callId: String, atMs: Long) = Unit

        override suspend fun expire(beforeMs: Long, nowMs: Long) = Unit

        override suspend fun storeRingKey(groupId: String, did: String, key: GroupRingKey, latest: Long) {
            if ((ringKeys["$groupId $did"]?.first ?: -1) < key.n) ringKeys["$groupId $did"] = key.n to Base64Url.encode(key.key)
        }

        override suspend fun ringKeyOf(groupId: String, did: String): ByteArray? = null
    }

    private val callState = MutableStateFlow(GroupCallState())
    private val controller: GroupCallController = mock { on { state } doReturn callState }

    private fun handler(endCheck: GroupCallEndCheck = mock()) = IncomingGroupCallHandler(
        sender,
        calls,
        object : GroupCallAnnouncer {
            override suspend fun started(call: GroupCall): NotificationKind? {
                announced += call.callId
                return null
            }

            override fun callEnded(callId: String) {
                unrung += callId
            }
        },
        { controller },
        endCheck,
        mock(),
        StorageClock { NOW },
    )

    private val handler = handler()

    private fun conversation(type: ConversationType, id: String = GROUP) = Conversation(id, "Group", emptyList(), null, 0, false, 0, 0, type, ConversationStatus.ACTIVE, null)

    private suspend fun resolvesTo(type: ConversationType, id: String = GROUP) {
        whenever(sender.resolve(MEMBER)).thenReturn(ControlFrameSender.Resolved(conversation(type, id), OUR))
    }

    private val start get() = GroupCallCodec.startFrameOf(GroupCallStart(GROUP, CALL, secret, GroupCallMedia.VIDEO), MEMBER, OUR)

    @Test
    fun `a start from a member is recorded and announced once, however often the journal runs it`() = runTest {
        resolvesTo(ConversationType.GROUP)

        val new = List(3) { handler.handleMessage(start) }

        assertEquals("only the first run says the call is new", listOf(true, false, false), new)
        assertEquals(listOf(CALL), announced)
        assertEquals(MEMBER, known.getValue(CALL).starterDid)
    }

    @Test
    fun `a start our own other device sent shows as our outgoing call and rings nobody`() = runTest {
        whenever(sender.resolveOwn(MEMBER, GROUP)).thenReturn(ControlFrameSender.Resolved(conversation(ConversationType.GROUP), OUR))

        handler.handleMessage(InboundSync.mark(JSONObject(start), GROUP).toString())

        assertEquals(emptyList<String>(), announced)
        assertEquals(true, known.getValue(CALL).ownStart)
    }

    @Test
    fun `a start from a sender that is no member of the group it names is dropped`() = runTest {
        val dropped = mapOf<String, suspend () -> Unit>(
            "unknown sender" to { whenever(sender.resolve(MEMBER)).thenReturn(null) },
            "a direct chat" to { resolvesTo(ConversationType.DIRECT) },
            "another group" to { resolvesTo(ConversationType.GROUP, "g2") },
        )
        for ((_, arrange) in dropped) {
            arrange()
            handler.handleMessage(start)
        }

        assertEquals(emptyList<String>(), announced)
        assertEquals(emptyMap<String, GroupCall>(), known)
    }

    @Test
    fun `an end of the call this device is in counts only while nobody else is in it`() = runTest {
        resolvesTo(ConversationType.GROUP)
        handler.handleMessage(start)
        val other = GroupCallParticipant("pid", MEMBER, "Member", null, muted = false, camera = false, speaking = false, proven = true)

        callState.value = GroupCallState(GroupCallPhase.ACTIVE, callId = CALL, groupId = GROUP, participants = listOf(other))
        handler.handleMessage(GroupCallCodec.endFrameOf(GroupCallEnd(GROUP, CALL), MEMBER, OUR))
        assertEquals(emptyList<String>(), ended)

        callState.value = callState.value.copy(participants = emptyList())
        handler.handleMessage(GroupCallCodec.endFrameOf(GroupCallEnd(GROUP, CALL), MEMBER, OUR))
        assertEquals(listOf(CALL), ended)
        verify(controller, times(1)).onEndSeen(CALL)
    }

    @Test
    fun `an end closes the call of its group and stops its ring, and one for another call or group changes nothing`() = runTest {
        resolvesTo(ConversationType.GROUP)
        handler.handleMessage(start)

        handler.handleMessage(GroupCallCodec.endFrameOf(GroupCallEnd(GROUP, "3f2b8c1e-5a7d-4c9e-9b1a-0d4e6f8a2c11"), MEMBER, OUR))
        handler.handleMessage(GroupCallCodec.endFrameOf(GroupCallEnd("g2", CALL), MEMBER, OUR))
        assertEquals(emptyList<String>(), ended)
        assertEquals(emptyList<String>(), unrung)

        handler.handleMessage(GroupCallCodec.endFrameOf(GroupCallEnd(GROUP, CALL), MEMBER, OUR))
        assertEquals(listOf(CALL), ended)
        assertEquals(listOf(CALL), unrung)
    }

    @Test
    fun `an end counts at once from the starter, and from another member once nobody is in the room`() {
        val another = "did:peer:2.another"
        val unknown = GroupCallPeek(null)
        class Case(val name: String, val from: String, val peeks: List<GroupCallPeek>, val closedAt: Long?, val joinsAt: Long? = null)
        listOf(
            Case("end from the starter", MEMBER, emptyList(), closedAt = 0),
            Case("end from another member, 0", another, listOf(GroupCallPeek(0)), closedAt = 0),
            Case("end from another member, 1, then 0", another, listOf(GroupCallPeek(1), GroupCallPeek(0)), closedAt = 11_000),
            Case("end from another member, 1, then 1", another, listOf(GroupCallPeek(1), GroupCallPeek(1)), closedAt = null),
            Case("end from another member, timeout", another, listOf(unknown), closedAt = 0),
            Case("end from another member, 1, then unknown", another, listOf(GroupCallPeek(1), unknown), closedAt = 11_000),
            Case("joined meanwhile", another, listOf(GroupCallPeek(1)), closedAt = null, joinsAt = 5_000),
        ).forEach { case ->
            runTest {
                resolvesTo(ConversationType.GROUP)
                whenever(sender.resolve(another)).thenReturn(ControlFrameSender.Resolved(conversation(ConversationType.GROUP), OUR))
                known.clear()
                ended.clear()
                unrung.clear()
                callState.value = GroupCallState()
                var asked = 0
                whenever(controller.peekOnce(any())).thenAnswer { case.peeks[asked++] }
                val handler = handler(GroupCallEndCheck({ controller }, backgroundScope))
                handler.handleMessage(start)

                // The second says nothing new while the first is looked into
                repeat(2) { handler.handleMessage(GroupCallCodec.endFrameOf(GroupCallEnd(GROUP, CALL), case.from, OUR)) }
                val closed = mutableListOf<Long>()
                for (at in 0L..30_000L step 1_000) {
                    if (at == case.joinsAt) callState.value = GroupCallState(GroupCallPhase.JOINING, callId = CALL, groupId = GROUP)
                    if (at == case.joinsAt?.plus(1_000)) callState.value = GroupCallState()
                    runCurrent()
                    if (ended.isNotEmpty() && closed.isEmpty()) closed += at
                    advanceTimeBy(1_000)
                }

                assertEquals(case.name, listOfNotNull(case.closedAt), closed)
                assertEquals(case.name, case.peeks.size, asked)
                assertEquals(case.name, ended, unrung)
            }
        }
    }

    private fun ringKey(key: Any?, n: Any?, group: String = GROUP) = JSONObject()
        .put("type", DidCommTypes.GCALL_RING_KEY)
        .put("from", MEMBER)
        .put("to", OUR)
        .put("body", JSONObject().put("group_id", group).put("key", key).put("n", n))
        .toString()

    @Test
    fun `a ring key from a member is kept over a lower n only, and a short key or one from outside the group is dropped`() = runTest {
        val first = Base64Url.encode(ByteArray(32) { 1 })
        val second = Base64Url.encode(ByteArray(32) { 2 })
        resolvesTo(ConversationType.GROUP)

        handler.handleMessage(ringKey(first, 5))
        handler.handleMessage(ringKey(second, 5))
        handler.handleMessage(ringKey(second, 4))
        handler.handleMessage(ringKey(Base64Url.encode(ByteArray(31)), 9))
        handler.handleMessage(ringKey(second, -1))
        handler.handleMessage(ringKey(second, 9, group = "g2"))
        assertEquals(mapOf("$GROUP $MEMBER" to (5L to first)), ringKeys)

        handler.handleMessage(ringKey(second, 6))
        assertEquals(mapOf("$GROUP $MEMBER" to (6L to second)), ringKeys)

        whenever(sender.resolve(MEMBER)).thenReturn(null)
        handler.handleMessage(ringKey(first, 7))
        assertEquals(mapOf("$GROUP $MEMBER" to (6L to second)), ringKeys)
    }

    @Test
    fun `the plain ring key a linked device sent and one numbered far ahead of the clock are dropped`() = runTest {
        val key = Base64Url.encode(ByteArray(32) { 1 })
        resolvesTo(ConversationType.GROUP)
        val latest = NOW + GroupCallRules.RING_KEY_MAX_AHEAD_MS

        handler.handleMessage(JSONObject(ringKey(key, 5)).put("via", "did:peer:2.EzMemberTablet").toString())
        handler.handleMessage(ringKey(key, latest + 1))
        handler.handleMessage(JSONObject(ringKey(key, latest + 1)).put("type", DidCommTypes.GCALL_RING_KEY_DEVICE).put("via", "did:peer:2.EzMemberTablet").toString())
        assertEquals(emptyMap<String, Pair<Long, String>>(), ringKeys)

        handler.handleMessage(ringKey(key, latest))
        assertEquals(mapOf("$GROUP $MEMBER" to (latest to key)), ringKeys)
    }

    @Test
    fun `a linked device's ring key is filed under that device, and one that names no device is dropped`() = runTest {
        val key = Base64Url.encode(ByteArray(32) { 1 })
        resolvesTo(ConversationType.GROUP)
        val frame = JSONObject(ringKey(key, 5)).put("type", DidCommTypes.GCALL_RING_KEY_DEVICE)

        handler.handleMessage(frame.toString())
        assertEquals(emptyMap<String, Pair<Long, String>>(), ringKeys)

        handler.handleMessage(frame.put("via", "did:peer:2.EzMemberTablet").toString())
        assertEquals(mapOf("$GROUP did:peer:2.EzMemberTablet" to (5L to key)), ringKeys)
    }
}
