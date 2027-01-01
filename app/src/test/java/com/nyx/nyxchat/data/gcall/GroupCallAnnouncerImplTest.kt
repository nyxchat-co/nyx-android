package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.CallEngagement
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.domain.call.GenericRingPort
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallGatePort
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.gcall.GroupCallSeats
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.gcall.RING_PEEK_MAX_MS
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.repository.GroupRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mockingDetails
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify

/** What a start from another member does to the person: ring, a plain notification, or nothing at all. */
class GroupCallAnnouncerImplTest {
    private val now = 1_000_000L
    private val call = GroupCall("c", "g", "did:peer:2.s", GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), now, now, null, ownStart = false, joinedAtMs = null)

    private fun chat(muted: Boolean = false, hidden: Boolean = false): Conversation = mock {
        on { isMutedAt(any()) } doReturn muted
        on { isHidden } doReturn hidden
        on { type } doReturn ConversationType.GROUP
    }

    /** A mediator that answers every peek with [answer], after [takes] ms, and counts them and the parties that hold the room. */
    private class Mediator(val answer: GroupCallPeek, val takes: Long = 0) : GroupCallGatePort {
        var peeks = 0
        var holders = 0

        override fun hold(room: String) {
            holders++
        }

        override fun release(room: String) {
            holders--
        }

        override suspend fun open(ourDid: String, room: String, roomAuth: String) = error("not asked")

        override suspend fun join(room: String, auth: String, pid: String, failed: Int) = error("not asked")

        override suspend fun peek(room: String, auth: String, patient: Boolean): GroupCallPeek {
            peeks++
            kotlinx.coroutines.delay(takes)
            return answer
        }
    }

    private fun TestScope.announcer(ringer: GroupCallRinger, mediator: GroupCallGatePort = Mediator(GroupCallPeek(null)), engagement: CallEngagement = CallEngagement()) = GroupCallAnnouncerImpl(mock(), mock(), ringer, mock(), engagement, mediator, takeover(ringer, engagement), mock(), backgroundScope) { now + testScheduler.currentTime }

    /** Beside a phone no ring wake reached. */
    private fun TestScope.takeover(ringer: GroupCallRinger, engagement: CallEngagement) = GroupRingTakeover({ mock<GenericRingPort>() }, mock(), mock(), mock(), mock(), mock(), mock(), mock(), ringer, engagement, mock(), backgroundScope, { testScheduler.currentTime }, { now + testScheduler.currentTime })

    private class Row(val case: String, val chat: Conversation, val interrupting: Boolean = true, val members: Int = 3, val ageMs: Long = 0, val rings: Boolean, val shown: NotificationKind?)

    @Test
    fun `a start rings a small unmuted group under no Do Not Disturb while it is fresh, and otherwise notifies or stays silent`() = runTest {
        listOf(
            Row("muted", chat(muted = true), rings = false, shown = null),
            Row("muted and hidden", chat(muted = true, hidden = true), rings = false, shown = null),
            Row("hidden", chat(hidden = true), rings = false, shown = NotificationKind.CHAT),
            Row("small group, woken by the start or in front", chat(), rings = true, shown = null),
            Row("Do Not Disturb", chat(), interrupting = false, rings = false, shown = NotificationKind.CHAT),
            Row("large group", chat(), members = GroupCallRules.RING_MAX_MEMBERS + 1, rings = false, shown = NotificationKind.CHAT),
            Row("stale start", chat(), ageMs = GroupCallRules.RING_MAX_AGE_MS + 1, rings = false, shown = NotificationKind.CHAT),
        ).forEach { row ->
            val ringer: GroupCallRinger = mock()
            val shown = announcer(ringer).announce(call, row.chat, now + row.ageMs, row.interrupting, row.members)

            verify(ringer, if (row.rings) times(1) else never()).ring(any())
            assertEquals(row.case, row.shown, shown)
        }
    }

    @Test
    fun `a device with no seat in the group does not ring`() = runTest {
        for (seat in listOf(null, "did:peer:2.mine")) {
            val ringer: GroupCallRinger = mock()
            val conversations: ConversationDao = mock { onBlocking { getConversationById("g") } doReturn ConversationEntity(id = "g", displayName = "G", participants = "[]", timestamp = 0, type = "GROUP") }
            val groups: GroupRepository = mock {
                on { getGroupMembers("g") } doReturn flowOf(listOf(mock(), mock(), mock()))
                onBlocking { getOurGroupDid("g") } doReturn "did:peer:2.ours"
            }
            val seats: GroupCallSeats = mock { onBlocking { ours("did:peer:2.ours") } doReturn seat }
            val engagement = CallEngagement()
            val announcer = GroupCallAnnouncerImpl({ groups }, { conversations }, ringer, { true }, engagement, Mediator(GroupCallPeek(null)), takeover(ringer, engagement), mock(), backgroundScope, { seats }) { now + testScheduler.currentTime }

            val shown = announcer.started(call)

            verify(ringer, if (seat == null) never() else times(1)).ring(any())
            assertEquals(if (seat == null) NotificationKind.CHAT else null, shown)
            announcer.stopRing(call.callId)
        }
    }

    @Test
    fun `a start that waited two seconds or more is looked at first and rings unless its room is found empty`() {
        class Late(val case: String, val ageMs: Long, val answer: GroupCallPeek, val takes: Long = 0, val rings: Boolean, val peeks: Int)

        listOf(
            Late("fresh start is not peeked", 1_999, GroupCallPeek(0), rings = true, peeks = 0),
            Late("late start, empty room", 2_000, GroupCallPeek(0), rings = false, peeks = 1),
            Late("late start, someone in the room", 2_000, GroupCallPeek(2), rings = true, peeks = 1),
            Late("late start, one not_found", 2_000, GroupCallPeek(null, notFound = true), rings = false, peeks = 1),
            Late("late start, unknown answer", 2_000, GroupCallPeek(null), rings = true, peeks = 1),
            Late("late start, no answer in a second and a half", 2_000, GroupCallPeek(0), takes = 1_501, rings = true, peeks = 1),
        ).forEach { row ->
            runTest {
                val ringer: GroupCallRinger = mock()
                val mediator = Mediator(row.answer, row.takes)
                val shown = announcer(ringer, mediator).announce(call, chat(), now + row.ageMs, interrupting = true, members = 3)

                verify(ringer, if (row.rings) times(1) else never()).ring(any())
                assertEquals(row.case, if (row.rings) null else NotificationKind.CHAT, shown)
                assertEquals(row.case, row.peeks, mediator.peeks)
                // Only a ring's watch still holds the room
                testScheduler.runCurrent()
                assertEquals(row.case, if (row.rings) 1 else 0, mediator.holders)
            }
        }
    }

    @Test
    fun `a call that ended, was joined or met a call that is on while its room was looked at does not ring`() {
        listOf<Pair<String, (GroupCallAnnouncerImpl, CallEngagement) -> Unit>>(
            "joined here" to { announcer, _ -> announcer.stopRing(call.callId) },
            "ended" to { announcer, _ -> announcer.callEnded(call.callId) },
            "another call is on" to { _, engagement -> engagement.setGroup(true) },
        ).forEach { (case, event) ->
            runTest {
                val ringer: GroupCallRinger = mock()
                val engagement = CallEngagement()
                val announcer = announcer(ringer, Mediator(GroupCallPeek(2), takes = 1_000), engagement)

                val shown = async { announcer.announce(call, chat(), now + 5_000, interrupting = true, members = 3) }
                testScheduler.advanceTimeBy(500)
                event(announcer, engagement)

                assertEquals(case, NotificationKind.CHAT, shown.await())
                verify(ringer, never()).ring(any())
            }
        }
    }

    @Test
    fun `a ring stops when its room is found empty, and goes on while someone is in it`() {
        listOf(true to true, false to false).forEach { (empty, stops) ->
            runTest {
                val ringer: GroupCallRinger = mock()
                val mediator = Mediator(GroupCallPeek(if (empty) 0 else 1))
                announcer(ringer, mediator).announce(call, chat(), now, interrupting = true, members = 3)

                testScheduler.advanceTimeBy(6_001)

                verify(ringer, if (stops) times(1) else never()).missed(call.callId)
                assertEquals(1, mediator.peeks)
            }
        }
    }

    @Test
    fun `the room of a declined ring is looked at until it is empty or the ring would have been over, and nothing is said`() {
        // Every look an unanswered ring would still have made, and the one that finds no one
        listOf(GroupCallPeek(1) to GroupCallRules.RING_MAX_AGE_MS / RING_PEEK_MAX_MS - 1, GroupCallPeek(0) to 1L).forEach { (answer, atLeast) ->
            runTest {
                val ringer: GroupCallRinger = mock()
                val mediator = Mediator(answer)
                val announcer = announcer(ringer, mediator)
                announcer.announce(call, chat(), now, interrupting = true, members = 3)
                testScheduler.advanceTimeBy(1_000)

                announcer.declineRing(call.callId)
                verify(ringer).stop(call.callId)
                testScheduler.advanceTimeBy(GroupCallRules.RING_MAX_AGE_MS)

                assertTrue("looked ${mediator.peeks} times", mediator.peeks >= atLeast)
                if (answer.count == 0) assertEquals(1, mediator.peeks)
                assertEquals(0, mediator.holders)
                verify(ringer, never()).missed(any())
            }
        }
    }

    @Test
    fun `a ring nobody answered is one missed call, whatever ends it, and an answered or declined one is none`() {
        class Ending(val case: String, val missed: Int, val answer: GroupCallPeek = GroupCallPeek(1), val action: suspend (GroupCallAnnouncerImpl) -> Unit = {})

        listOf(
            Ending("the room is found empty, and the end comes after it", 1, GroupCallPeek(0)) { it.callEnded(call.callId) },
            Ending("the end comes, twice", 1) { announcer -> repeat(2) { announcer.callEnded(call.callId) } },
            Ending("the app locks", 1) { it.onLocked() },
            Ending("the ring is over by its age", 1),
            Ending("joined, and the end comes after it", 0) {
                it.stopRing(call.callId)
                it.callEnded(call.callId)
            },
            Ending("declined, and the end comes after it", 0) {
                it.declineRing(call.callId)
                it.callEnded(call.callId)
            },
            Ending("declined, and the app locks", 0) {
                it.declineRing(call.callId)
                it.onLocked()
            },
            Ending("declined, and the ring would be over by its age", 0) { it.declineRing(call.callId) },
        ).forEach { ending ->
            runTest {
                val ringer: GroupCallRinger = mock()
                val announcer = announcer(ringer, Mediator(ending.answer))
                announcer.announce(call, chat(), now, interrupting = true, members = 3)
                testScheduler.advanceTimeBy(6_001)

                ending.action(announcer)
                testScheduler.advanceTimeBy(GroupCallRules.RING_MAX_AGE_MS)

                assertEquals(ending.case, ending.missed, mockingDetails(ringer).invocations.count { it.method.name == "missed" })
            }
        }
    }

    @Test
    fun `no peek follows a ring once the person is in the call, declined it, the app locked or the call ended, and the room is given back`() {
        listOf<Pair<String, suspend (GroupCallAnnouncerImpl, CallEngagement) -> Unit>>(
            "in the call" to { _, engagement -> engagement.setGroup(true) },
            "joined here" to { announcer, _ -> announcer.stopRing(call.callId) },
            "ended" to { announcer, _ -> announcer.callEnded(call.callId) },
            "declined, and ended" to { announcer, _ ->
                announcer.declineRing(call.callId)
                announcer.callEnded(call.callId)
            },
            "declined, and locked" to { announcer, _ ->
                announcer.declineRing(call.callId)
                announcer.onLocked()
            },
            "locked, and declined after" to { announcer, _ ->
                announcer.onLocked()
                announcer.declineRing(call.callId)
            },
            "locked" to { announcer, _ -> announcer.onLocked() },
        ).forEach { (case, action) ->
            runTest {
                val engagement = CallEngagement()
                val mediator = Mediator(GroupCallPeek(1))
                val announcer = announcer(mock(), mediator, engagement)
                announcer.announce(call, chat(), now, interrupting = true, members = 3)
                testScheduler.advanceTimeBy(6_001)

                action(announcer, engagement)
                testScheduler.advanceTimeBy(GroupCallRules.RING_MAX_AGE_MS)

                assertEquals(case, 1, mediator.peeks)
                assertEquals(case, 0, mediator.holders)
            }
        }
    }
}
