package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.CallDevices
import com.nyx.nyxchat.data.call.CallEngagement
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallEffect
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallHandledHow
import com.nyx.nyxchat.domain.call.CallHandledSync
import com.nyx.nyxchat.domain.call.CallHarness
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.GroupHandOver
import com.nyx.nyxchat.domain.call.offer
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallEndCheck
import com.nyx.nyxchat.domain.gcall.GroupCallGatePort
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.gcall.GroupRingFrame
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock

/** A phone with the real 1:1 call machine, whose generic ring a group call's start and ring find. */
class GroupRingTakeoverTest {

    private class Phone(private val test: TestScope, muted: Boolean = false, hidden: Boolean = false, private val ownDid: String = US) {
        /** What the person got, in order. */
        val seen = mutableListOf<String>()
        val engagement = CallEngagement()
        val oneToOne = CallHarness(test)

        /** How many the room holds, null while it does not answer. */
        var inRoom: Int? = 2
        var peekTakes = 0L

        /** How far the phone's own clock is ahead of the mediator's. */
        var clockError = 0L

        /** When the last message of the mediator's queue was handled. */
        private var lastMessageAt = 0L
        private val mediator: WebSocketRepository = mock { on { queueQuietMs() } doAnswer { oneToOne.now - lastMessageAt } }

        private val now get() = WALL + test.testScheduler.currentTime
        private val began = mutableMapOf<String, Long>()
        private var callId = CALL
        private val known = mutableMapOf<String, GroupCall>()
        private var databaseOpen = true
        private val calls: GroupCallRepository = mock {
            onBlocking { get(any()) } doSuspendableAnswer {
                if (!databaseOpen) throw KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE)
                known[it.getArgument(0)]
            }
        }
        private val chat = ConversationEntity(id = GROUP, displayName = "G", participants = "[]", timestamp = 0, type = "GROUP", isHidden = hidden, mutedUntil = Long.MAX_VALUE.takeIf { muted })
        private val conversations: ConversationDao = mock { onBlocking { getConversationById(GROUP) } doReturn chat }
        private val members: GroupMemberDao = mock {
            onBlocking { getOurGroupDid(GROUP) } doReturn US
            onBlocking { getMemberCount(GROUP) } doReturn 3
        }
        private val groups: GroupRepository = mock { on { getGroupMembers(GROUP) } doReturn flowOf(listOf(mock(), mock(), mock())) }
        private val gate: GroupCallGatePort = mock {
            onBlocking { peek(any(), any(), any()) } doSuspendableAnswer {
                delay(peekTakes)
                GroupCallPeek(inRoom)
            }
        }
        private val controller: GroupCallController = mock {
            on { state } doReturn MutableStateFlow(GroupCallState())
            onBlocking { peekOnce(any()) } doSuspendableAnswer {
                delay(peekTakes)
                GroupCallPeek(inRoom)
            }
        }
        private val endCheck = GroupCallEndCheck({ controller }, test.backgroundScope)
        private val notifier = object : IncomingNotifier {
            override fun notifyIncoming(kind: NotificationKind) {
                seen += "notice"
            }

            override fun notifyLate(kind: NotificationKind) = Unit
        }

        /** The words of this phone's rings for its other devices, with the age of the call told with each. */
        val told = mutableListOf<Triple<String, CallHandledHow, Long>>()
        private val handled = object : CallHandledSync by CallHandledSync.None {
            override suspend fun group(groupId: String, callId: String, how: CallHandledHow, ageMs: Long) {
                told += Triple(callId, how, ageMs)
            }
        }

        /** The calls whose ring was taken down. */
        val stopped = mutableListOf<String>()

        private val ringer = object : GroupCallRinger {
            override fun ring(call: GroupCall) {
                seen += "group ring"
            }

            override fun stop(callId: String) {
                stopped += callId
            }

            override fun answered(callId: String, confirmed: Boolean) {
                seen += if (confirmed) "joined, confirmed" else "joined"
            }

            override fun missed(callId: String) {
                seen += "missed"
            }
        }
        private val takeover = GroupRingTakeover({ oneToOne.manager }, oneToOne.environment, calls, { conversations }, { members }, {
            object : CallDevices by CallDevices.None {
                override suspend fun ownDevice(ourRoot: String) = ownDid
            }
        }, gate, endCheck, ringer, engagement, { mediator }, test.backgroundScope, { oneToOne.now }, { now + clockError }, { handled })
        val announcer = GroupCallAnnouncerImpl({ groups }, { conversations }, ringer, { true }, engagement, gate, takeover, notifier, test.backgroundScope) { now + clockError }

        /** The starter starts the call now; its frames are read when [start] and [ring] say so. */
        fun callBegins(id: String = CALL) {
            callId = id
            began[id] = now
        }

        suspend fun wake(id: Long = 1): Boolean = oneToOne.handle(CallEvent.RingWake(0, null, id))

        suspend fun start(callId: String = this.callId) {
            val started = began.getValue(callId)
            val call = GroupCall(callId, GROUP, THEM, GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), started, started, null, ownStart = false, joinedAtMs = null)
            known[callId] = call
            announcer.started(call)?.let { notifier.notifyIncoming(it) }
            pass(0)
        }

        /** The call's `gcall-ring` is read, with the id [ringId] of its wake: the first call's is 1 and the next one's 2. */
        fun ring(callId: String = this.callId, ringId: Long? = if (callId == NEXT_CALL) 2 else 1) {
            announcer.rang(GroupRingFrame(GROUP, callId, THEM, ownDid, ageMs = now - began.getValue(callId), ringId))
            pass(0)
        }

        fun ends(callId: String = this.callId) {
            known[callId] = with(known.getValue(callId)) { GroupCall(callId, groupId, starterDid, media, GroupCallStatus.ENDED, null, startedAtMs, receivedAtMs, now, ownStart, joinedAtMs) }
            announcer.callEnded(callId)
        }

        /** A member who did not start the call says that it is over. */
        fun saidToBeOver() {
            val over = known.getValue(callId)
            endCheck.start(over) { ends(over.callId) }
            pass(0)
        }

        /** The app lock: the session closes with the keys still there, then the database, and Navia after it. */
        suspend fun locks() {
            oneToOne.environment.sessionUsable = false
            announcer.onLocked()
            oneToOne.handle(CallEvent.AppLocked)
            oneToOne.handle(CallEvent.SessionClosed)
            databaseOpen = false
            pass(250)
            oneToOne.environment.closeKeys()
        }

        /** A PIN: the database is there for the session that opens, and Navia after it. */
        suspend fun opens() {
            databaseOpen = true
            oneToOne.handle(CallEvent.SessionOpened)
            pass(250)
            oneToOne.environment.openKeys()
        }

        suspend fun answer() = oneToOne.handle(CallEvent.AnswerTapped)

        suspend fun confirm() = oneToOne.handle(CallEvent.AddressConfirmed)

        suspend fun decline() = oneToOne.handle(CallEvent.Decline)

        /** Another device of ours did [how] with the call. */
        fun elsewhere(how: CallHandledHow, id: String = callId, group: String = GROUP) = announcer.handledElsewhere(id, group, how)

        /** The unlock the Answer on the group ring asked for is given up on. */
        fun givesUpTheUnlock() = announcer.answerGivenUp(callId)

        /** Answer and the PIN pad that follows are given up on, on the generic ring. */
        suspend fun closesThePad() = oneToOne.handle(CallEvent.AnswerTakenBack)

        /** The Decline of the group call's own ring. */
        fun declinesGroupRing(id: String = callId) = announcer.declineRing(id)

        /** The person joined the call that rang here, and leaves it. */
        fun joinsAndLeaves() {
            announcer.stopRing(callId)
            engagement.setGroup(true)
            pass(500)
            engagement.setGroup(false)
        }

        fun pass(ms: Long) = oneToOne.advance(ms)

        /** [ms] in which older messages come in. */
        fun backlog(ms: Long) = repeat((ms / 250).toInt()) {
            lastMessageAt = oneToOne.now
            pass(250)
        }

        val notFound get() = oneToOne.state.ended?.failure == CallFailure.GROUP_CALL_UNAVAILABLE

        /** [seen], with the generic missed-call notices that were not taken back. */
        fun got(): List<String> = seen + List(oneToOne.effects.count { it is CallEffect.NotifyMissedCall } - oneToOne.effects.count { it is CallEffect.ClearMissedCall }) { "generic missed" }
    }

    private class Row(val case: String, val got: List<String>, val phase: CallPhase = CallPhase.IDLE, val muted: Boolean = false, val hidden: Boolean = false, val steps: suspend Phone.() -> Unit)

    private fun check(vararg rows: Row) = rows.forEach { row ->
        runTest {
            val phone = Phone(this, row.muted, row.hidden)
            phone.callBegins()

            row.steps(phone)

            assertEquals(row.case, row.got, phone.got())
            assertEquals(row.case, row.phase, phone.oneToOne.state.phase)
        }
    }

    @Test
    fun `an answer at a Tor level joins once the person confirmed the address, with that word`() = check(
        Row("confirmed before the start is read", listOf("joined, confirmed")) {
            answersOverTor()
            confirm()
            ring()
            pass(8_000)
            start()
            pass(250)
            assertEquals(GroupHandOver(CALL), oneToOne.state.handOver)
        },
        Row("confirmed after it", listOf("joined, confirmed")) {
            answersOverTor()
            ring()
            start()
            pass(20_000)
            assertEquals(emptyList<String>(), got())
            assertTrue(oneToOne.state.asksAddress)
            confirm()
            pass(250)
        },
        Row("declined", emptyList(), CallPhase.ENDED) {
            answersOverTor()
            ring()
            decline()
            start()
            pass(12_000)
        },
        Row("the call ends while it is asked", emptyList(), CallPhase.ENDED) {
            answersOverTor()
            ring()
            start()
            pass(1_000)
            ends()
            pass(250)
            assertFalse(oneToOne.state.asksAddress)
            assertFalse(notFound)
        },
        Row("nobody answers the question for 45 s, counted from the question", emptyList(), CallPhase.ENDED) {
            answersOverTor()
            ring()
            start()
            pass(20_000)
            locks()
            pass(250)
            opens()
            answer()
            pass(44_500)
            assertTrue(oneToOne.state.asksAddress)
            pass(750)
            assertTrue(notFound)
        },
        Row("no start comes while it is asked", emptyList(), CallPhase.ENDED) {
            answersOverTor()
            ring()
            pass(10_250)
            assertFalse(oneToOne.state.asksAddress)
            assertTrue(notFound)
        },
        Row("the app locks after it was confirmed: the next answer asks again", listOf("joined, confirmed")) {
            answersOverTor()
            confirm()
            ring()
            locks()
            opens()
            answer()
            start()
            pass(1_000)
            assertEquals(emptyList<String>(), got())
            confirm()
            pass(250)
        },
        Row("the ring ran out before the call was found: its window asks again", listOf("joined")) {
            answersOverTor()
            confirm()
            pass(CallConstants.FETCH_WAIT_TOR_MS)
            start()
            ring()
            pass(250)
        },
        Row("a level that needs no question", listOf("joined")) {
            wake()
            answer()
            assertFalse(oneToOne.state.asksAddress)
            ring()
            start()
            pass(250)
        },
    )

    @Test
    fun `a call another device of ours answered or declined rings and is noticed no more, whenever the word comes`() = check(
        *CallHandledHow.entries.flatMap { how ->
            listOf(
                Row("${how.wire} before the wake's ring is read", emptyList()) {
                    wake()
                    elsewhere(how)
                    ring()
                    start()
                    pass(12_000)
                    ends()
                },
                Row("${how.wire} before the start of a call that no wake rang", emptyList()) {
                    elsewhere(how)
                    start()
                    pass(1_000)
                    ends()
                },
                Row("${how.wire} between the two frames", emptyList()) {
                    wake()
                    ring()
                    elsewhere(how)
                    pass(250)
                    start()
                    pass(12_000)
                    ends()
                },
                Row("${how.wire} while the group ring is up", listOf("group ring")) {
                    start()
                    elsewhere(how)
                    pass(1_000)
                    assertEquals(listOf(CALL), stopped)
                    ends()
                },
            )
        }.toTypedArray(),
    )

    @Test
    fun `a ring the person answered here goes on whatever another device did`() = check(
        Row("answered on the generic ring", listOf("joined")) {
            wake()
            answer()
            ring()
            elsewhere(CallHandledHow.DECLINED)
            start()
            pass(1_000)
            assertEquals(emptyList<String>(), stopped)
        },
        Row("answered on the group ring, the PIN pad up", listOf("group ring")) {
            start()
            announcer.answering(CALL)
            elsewhere(CallHandledHow.DECLINED)
            pass(1_000)
            assertEquals(emptyList<String>(), stopped)
        },
    )

    @Test
    fun `an Answer that is taken back lets the word that came meanwhile end the ring, with no missed call`() = check(
        Row("on the group ring", listOf("group ring")) {
            start()
            announcer.answering(CALL)
            elsewhere(CallHandledHow.DECLINED)
            pass(1_000)

            givesUpTheUnlock()

            assertEquals(listOf(CALL), stopped)
            pass(45_000)
            ends()
        },
        Row("on the generic ring", emptyList()) {
            oneToOne.environment.keyguardLocked = true
            wake()
            answer()
            ring()
            elsewhere(CallHandledHow.DECLINED)
            start()
            pass(1_000)

            closesThePad()

            pass(45_000)
            ends()
        },
    )

    @Test
    fun `a word that names another group is not of the call`() = check(
        Row("before its start", listOf("group ring")) {
            elsewhere(CallHandledHow.DECLINED, group = "another")
            // Nothing rang yet for that stop to reach
            stopped.clear()
            start()
            pass(1_000)
            assertEquals(emptyList<String>(), stopped)
        },
    )

    @Test
    fun `a Decline of either ring is told to the other devices, the generic one's once its call is known`() {
        runTest {
            val phone = Phone(this)
            phone.callBegins()
            phone.start()
            phone.pass(3_000)

            phone.declinesGroupRing()
            phone.pass(250)

            assertEquals(listOf(Triple(CALL, CallHandledHow.DECLINED, 3_000L)), phone.told)
        }
        runTest {
            val phone = Phone(this)
            phone.callBegins()
            phone.wake()
            phone.decline()
            phone.pass(3_000)
            assertTrue(phone.told.isEmpty())

            phone.ring()
            phone.pass(250)
            phone.start()

            assertEquals(listOf(Triple(CALL, CallHandledHow.DECLINED, 3_000L)), phone.told)
        }
        runTest {
            val phone = Phone(this)
            phone.callBegins()
            phone.wake()
            phone.ring()
            phone.start()

            phone.ends()
            phone.pass(250)

            assertTrue("a ring nobody declined is told to nobody", phone.told.isEmpty())
        }
    }

    private suspend fun Phone.answersOverTor() {
        oneToOne.environment.usesTor = true
        wake()
        answer()
        assertTrue("asked before anything is read", oneToOne.state.asksAddress)
    }

    @Test
    fun `a group call that woke the phone rings, joins or is missed once, in whatever order its frames are read`() = check(
        Row("not answered: the group ring replaces the generic one", listOf("group ring")) {
            wake()
            ring()
            start()
            pass(250)
        },
        Row("start first", listOf("group ring")) {
            wake()
            start()
            ring()
            pass(12_000)
        },
        Row("answered, start late", listOf("joined")) {
            wake()
            answer()
            ring()
            pass(9_000)
            start()
            pass(250)
        },
        Row("answered, start first", listOf("joined")) {
            wake()
            answer()
            start()
            pass(1_000)
            ring()
            pass(12_000)
        },
        Row("answered while the start is awaited", listOf("joined")) {
            wake()
            ring()
            pass(3_000)
            answer()
            start()
            pass(250)
        },
        Row("declined while the start is awaited", emptyList(), CallPhase.ENDED) {
            wake()
            ring()
            pass(3_000)
            decline()
            start()
            pass(12_000)
        },
        Row("the ring comes twice", listOf("joined")) {
            wake()
            answer()
            start()
            repeat(2) { ring() }
        },
        Row("the start never comes", listOf("missed"), CallPhase.ENDED) {
            wake()
            ring()
            pass(10_250)
        },
        Row("answered, behind a queue of older messages", listOf("joined")) {
            wake()
            answer()
            ring()
            backlog(6_000)
            pass(6_000)
            start()
            pass(250)
        },
        Row("answered, behind a queue that does not end", emptyList(), CallPhase.ENDED) {
            wake()
            answer()
            ring()
            backlog(44_750)
            assertEquals(CallPhase.FETCHING, oneToOne.state.phase)
            backlog(500)
            assertTrue(notFound)
        },
        Row("answered, behind a queue of 30 s", listOf("joined")) {
            wake()
            answer()
            ring()
            backlog(30_000)
            pass(9_000)
            start()
            pass(250)
        },
        Row("not answered, behind a queue that does not end: 45 s from its sending", listOf("missed"), CallPhase.ENDED) {
            pass(10_000)
            wake()
            ring()
            backlog(34_750)
            assertEquals(emptyList<String>(), got())
            backlog(500)
        },
        Row("answered, and the keyguard locks with no event before the start is read: it rings, and does not join", listOf("group ring")) {
            wake()
            answer()
            ring()
            oneToOne.environment.keyguardLocked = true
            start()
            pass(250)
        },
        Row("over when it is read, not answered", listOf("missed"), CallPhase.ENDED) {
            wake()
            start()
            ends()
            ring()
        },
        Row("over when it is read, answered: the window says so", emptyList(), CallPhase.ENDED) {
            wake()
            answer()
            start()
            ends()
            ring()
            assertFalse(notFound)
        },
        Row("answered, and the start comes after the wait: it rings by its own rule", listOf("group ring"), CallPhase.ENDED) {
            wake()
            answer()
            ring()
            pass(10_250)
            start()
        },
        Row("answered, and its ring does not come: it rings while it is on", listOf("group ring")) {
            wake()
            answer()
            start()
            pass(12_000)
        },
        Row("answered, its ring does not come, and the call ends meanwhile", listOf("notice", "generic missed"), CallPhase.ENDED) {
            wake()
            answer()
            start()
            pass(5_000)
            ends()
            pass(12_000)
        },
        Row("answered, said to be over, and its room is empty", emptyList(), CallPhase.ENDED) {
            wake()
            answer()
            start()
            inRoom = 0
            peekTakes = 1_000
            saidToBeOver()
            ring()
            pass(1_250)
        },
        Row("answered, said to be over, and its room is not empty", listOf("joined")) {
            wake()
            answer()
            start()
            peekTakes = 1_000
            saidToBeOver()
            ring()
            assertEquals(emptyList<String>(), got())
            pass(1_250)
        },
        Row("a one-to-one call is almost over", listOf("group ring")) {
            wake()
            engagement.set(true)
            start()
            ring()
            pass(1_000)
            engagement.set(false)
            pass(250)
        },
        Row("a group call is on", listOf("notice")) {
            wake()
            engagement.setGroup(true)
            start()
            ring()
        },
        Row("the phone's clock is an hour fast: the mediator's age counts", listOf("group ring")) {
            clockError = 3_600_000
            wake()
            ring()
            start()
            pass(250)
        },
        Row("its start rang here before the late wake did", listOf("group ring")) {
            start()
            wake()
            ring()
        },
        Row("its start rang here, and the person answered the generic ring", listOf("group ring", "joined")) {
            start()
            wake()
            answer()
            ring()
        },
    )

    @Test
    fun `a claimed ring goes on through an app lock, to its answer or to one missed call`() = check(
        Row("answered after the lock", listOf("joined")) {
            wake()
            ring()
            locks()
            pass(20_000)
            assertEquals(CallPhase.PENDING_UNLOCK, oneToOne.state.phase)
            opens()
            answer()
            start()
            pass(250)
        },
        Row("not answered", listOf("missed")) {
            wake()
            ring()
            locks()
            pass(50_000)
        },
        Row("answered, locked, and answered again with the PIN", listOf("joined")) {
            wake()
            answer()
            ring()
            locks()
            opens()
            answer()
            oneToOne.handle(CallEvent.PinVerified)
            start()
            pass(250)
        },
        Row("answered before the lock, and the start comes after it", listOf("missed")) {
            wake()
            answer()
            pass(20_000)
            ring()
            locks()
            opens()
            start()
            pass(250)
        },
        Row("answered before the lock, which comes while the room is looked at", listOf("missed")) {
            wake()
            answer()
            pass(20_000)
            peekTakes = 1_000
            start()
            ring()
            locks()
            opens()
            pass(1_250)
        },
    )

    @Test
    fun `a call whose generic ring ended before its frames were read never rings again, but for one that was answered`() = check(
        Row("declined", emptyList(), CallPhase.ENDED) {
            wake()
            decline()
            pass(5_000)
            start()
            pass(1_000)
            ring()
            pass(12_000)
        },
        Row("declined, and its ring expired", listOf("notice"), CallPhase.ENDED) {
            wake()
            decline()
            pass(30_000)
            start()
            pass(12_000)
        },
        Row("missed", listOf("missed")) {
            wake()
            pass(41_000)
            start()
            ring()
        },
        Row("missed beside a second wake: the generic notice is that caller's", listOf("missed", "generic missed")) {
            wake()
            wake(id = 2)
            pass(41_000)
            start()
            ring()
        },
        Row("missed, and its ring expired: nothing ties the start to the ring", listOf("notice", "generic missed"), CallPhase.ENDED) {
            wake()
            pass(3_600_000)
            start()
            pass(2_000)
        },
        Row("answered, nothing found in time", listOf("joined")) {
            wake()
            answer()
            pass(20_000)
            start()
            ring()
            pass(250)
        },
        Row("answered, and the room does not answer", listOf("group ring")) {
            wake()
            answer()
            pass(20_000)
            inRoom = null
            start()
            ring()
            pass(250)
        },
        Row("answered, and nobody is in the room", listOf("notice")) {
            wake()
            answer()
            pass(20_000)
            inRoom = 0
            start()
            ring()
            pass(250)
        },
        Row("answered, and the app is behind another one", listOf("group ring")) {
            wake()
            answer()
            pass(20_000)
            oneToOne.environment.inForeground = false
            start()
            ring()
            pass(250)
        },
        Row("answered, and its ring expired: it rings, however old", listOf("group ring")) {
            wake()
            pass(35_000)
            answer()
            pass(30_000)
            start()
            pass(2_000)
        },
        Row("answered, and another caller rings while the room is looked at", listOf("missed"), CallPhase.PENDING_UNLOCK) {
            wake()
            answer()
            pass(20_000)
            peekTakes = 1_000
            start()
            ring()
            wake(id = 2)
            pass(1_250)
        },
        Row("answered, over a minute ago, and only the start is read", listOf("notice", "generic missed"), CallPhase.ENDED) {
            wake()
            answer()
            pass(90_000)
            start()
            pass(2_000)
        },
    )

    @Test
    fun `the start of a muted or hidden chat, or of a call another ring was up for, leaves the generic ring to its own call`() = check(
        Row("muted", emptyList(), CallPhase.PENDING_UNLOCK, muted = true) {
            wake()
            ring(ringId = 2)
            start()
            pass(12_000)
        },
        Row("hidden: the start's own notification", listOf("notice"), CallPhase.PENDING_UNLOCK, hidden = true) {
            wake()
            ring(ringId = 2)
            start()
            pass(12_000)
        },
        Row("muted, and the wake was its own: the generic ring ends", emptyList(), CallPhase.ENDED, muted = true) {
            wake()
            ring()
        },
        Row("a ring without an id claims nothing", listOf("notice"), CallPhase.PENDING_UNLOCK) {
            wake()
            ring(ringId = null)
            start()
            pass(12_000)
        },
        Row("a wake of another ring", listOf("notice"), CallPhase.PENDING_UNLOCK) {
            wake()
            pass(6_000)
            callBegins()
            start()
            ring(ringId = 2)
            pass(12_000)
        },
    )

    @Test
    fun `a linked device takes the ring sent to its own DID, though the group names the root`() = runTest {
        val phone = Phone(this, ownDid = "did:peer:2.ourTablet")
        phone.callBegins()
        phone.wake()
        phone.answer()
        phone.ring()
        phone.pass(9_000)
        phone.start()
        phone.pass(250)

        assertEquals(listOf("joined"), phone.got())
    }

    @Test
    fun `an offer that takes the generic ring while a start is awaited keeps it, and the start does not ring`() = runTest {
        val phone = Phone(this)
        phone.callBegins()
        phone.wake()
        phone.answer()
        phone.ring()

        phone.oneToOne.receive(offer(CallIds.HIGH_ID), ringId = 1)
        phone.pass(250)
        phone.start()

        assertEquals(CallPhase.ACCEPTING, phone.oneToOne.state.phase)
        assertEquals(CallIds.HIGH_ID, phone.oneToOne.state.call?.callId)
        assertEquals(listOf("notice"), phone.got())
    }

    @Test
    fun `a late ring for a call the person let go leaves the generic ring of a later call alone`() = runTest {
        val phone = Phone(this)
        phone.callBegins()
        phone.wake()
        phone.decline()
        phone.pass(1_000)
        phone.wake(id = 2)

        phone.start()
        phone.ring()

        assertEquals(CallPhase.PENDING_UNLOCK, phone.oneToOne.state.phase)
        assertEquals(emptyList<String>(), phone.got())
    }

    @Test
    fun `a call that begins after the person let another ring go rings, once its own ring shows that`() = runTest {
        val phone = Phone(this)
        phone.wake()
        phone.pass(10_000)
        phone.decline()
        phone.pass(6_000)
        phone.callBegins()

        phone.start()
        assertEquals(emptyList<String>(), phone.got())
        phone.ring(ringId = 2)
        phone.pass(1_500)

        assertEquals(listOf("group ring"), phone.got())
    }

    @Test
    fun `the next call of the group rings by itself seconds after one was declined, missed, ended or left`() {
        val firsts = mapOf<String, suspend Phone.() -> Unit>(
            "woken and read at once" to {
                wake()
                ring()
                start()
            },
            "woken and read 4 s later" to {
                wake()
                pass(4_000)
                ring()
                start()
            },
            "not woken" to {
                start()
                ring()
            },
        )
        val endings = mapOf<String, suspend Phone.() -> Unit>(
            "declined" to { declinesGroupRing() },
            "missed" to { pass(46_000) },
            "ended" to { ends() },
            "left" to { joinsAndLeaves() },
            "left, and said to be over" to {
                joinsAndLeaves()
                saidToBeOver()
            },
        )
        val seconds = mapOf<String, suspend Phone.() -> Unit>(
            "woken" to {
                assertTrue("the wake rings", wake(id = 2))
                pass(1_000)
                ring()
                start()
            },
            "woken, start first" to {
                assertTrue("the wake rings", wake(id = 2))
                pass(1_000)
                start()
                ring()
            },
            "not woken" to {
                start()
                ring()
            },
        )
        for ((first, reads) in firsts) {
            for ((ending, end) in endings) {
                for (gap in GAPS) {
                    for ((second, comes) in seconds) {
                        runTest {
                            val case = "$first, $ending, $gap ms later $second"
                            val phone = Phone(this)
                            phone.callBegins()
                            phone.reads()
                            phone.pass(250)
                            phone.end()
                            phone.pass(gap)
                            val before = phone.got()

                            phone.callBegins(NEXT_CALL)
                            phone.comes()
                            phone.pass(12_000)

                            assertEquals(case, before + "group ring", phone.got())
                            assertEquals(case, CallPhase.IDLE, phone.oneToOne.state.phase)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `a ring that comes twice before its wake silences that wake alone`() = runTest {
        val phone = Phone(this)
        phone.callBegins()
        phone.start()
        repeat(2) { phone.ring() }
        phone.declinesGroupRing()

        assertFalse("its own wake", phone.wake(id = 1))
        assertTrue("the next call's", phone.wake(id = 2))
    }

    @Test
    fun `the next call of the group rings and is joined seconds after one that rang on a locked phone and was not read`() {
        val endings = mapOf<Pair<String, List<String>>, suspend Phone.() -> Unit>(
            ("declined" to emptyList<String>()) to { decline() },
            ("missed" to listOf("missed")) to { pass(41_000) },
        )
        for ((ending, end) in endings) {
            for (gap in GAPS) {
                runTest {
                    val case = "${ending.first}, $gap ms later"
                    val phone = Phone(this)
                    phone.callBegins()
                    phone.wake()
                    phone.end()
                    phone.pass(gap)

                    phone.callBegins(NEXT_CALL)
                    assertTrue(case, phone.wake(id = 2))
                    phone.answer()
                    phone.ring(CALL)
                    phone.ring()
                    phone.start(CALL)
                    phone.ends(CALL)
                    phone.start()
                    phone.pass(12_000)

                    assertEquals(case, ending.second + "joined", phone.got())
                }
            }
        }
    }

    @Test
    fun `what is known of a call's ring is kept for the calls heard of last`() {
        for ((later, got) in listOf(63 to emptyList(), 64 to listOf("group ring"))) {
            runTest {
                val phone = Phone(this)
                phone.callBegins()
                phone.declinesGroupRing()

                repeat(later) { phone.declinesGroupRing("another $it") }
                phone.wake()
                phone.ring()
                phone.start()
                phone.pass(250)

                assertEquals("$later later calls", got, phone.got())
            }
        }
    }

    private companion object {
        const val WALL = 1_700_000_000_000L
        const val GROUP = "g"
        const val CALL = "c"
        const val NEXT_CALL = "d"
        val GAPS = listOf(3_000L, 10_000L, 30_000L)
        const val US = "did:peer:2.us"
        const val THEM = "did:peer:2.them"
    }
}
