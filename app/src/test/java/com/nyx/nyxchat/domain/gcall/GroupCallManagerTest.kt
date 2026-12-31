package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.data.gcall.GroupCallKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The group call state machine (`docs/protocols/group-calls.md`) on a clock the test moves. */
class GroupCallManagerTest {
    private var now = 1_000L
    private val manager = GroupCallManager { now }
    private val ourDid = "did:peer:2.us"
    private val bob = "did:peer:2.bob"
    private val roster = mapOf(bob to RosterEntry("Bob", null), "did:peer:2.carol" to RosterEntry("Carol", null))
    private val callId = "0b1f0c9e-2f4f-4a52-8f47-3a6d6d1d7a10"
    private val lowerId = "0000aaaa-2f4f-4a52-8f47-3a6d6d1d7a10"
    private val secret = ByteArray(32) { 1 }
    private val start = GroupCallStart("g1", callId, secret, GroupCallMedia.AUDIO)
    private val effects = ArrayList<GroupCallEffect>()

    private fun handle(event: GroupCallEvent): Boolean = manager.handle(event).also { drain() }

    private fun drain() {
        effects += takeEffects(manager)
    }

    private fun liveCall(id: String) = GroupCall(id, "g1", bob, GroupCallMedia.AUDIO, GroupCallStatus.LIVE, secret, 0, 0, null, ownStart = false, joinedAtMs = null)

    private fun connected() {
        handle(GroupCallEvent.Start(start, ourDid, roster))
        handle(GroupCallEvent.Opened(1))
        handle(GroupCallEvent.Granted(2))
        handle(GroupCallEvent.MediaConnected)
        effects.clear()
    }

    @Test
    fun `should open the room, ask for a seat, connect, and only then announce when starting`() {
        // Given / When
        handle(GroupCallEvent.Start(start, ourDid, roster))
        handle(GroupCallEvent.Opened(1))
        handle(GroupCallEvent.Granted(2))
        handle(GroupCallEvent.MediaConnected)

        // Then
        assertEquals(
            listOf(
                GroupCallEffect.OpenRoom(1, ourDid, callId),
                GroupCallEffect.RequestJoin(2, callId),
                GroupCallEffect.ConnectMedia(2, callId),
                GroupCallEffect.AnnounceStart(start),
                GroupCallEffect.SetMicrophone(true),
                GroupCallEffect.SetCamera(false),
                GroupCallEffect.MarkJoined(callId),
            ),
            effects,
        )
        assertEquals(GroupCallPhase.ACTIVE, manager.state.value.phase)
    }

    @Test
    fun `should join with the microphone on however the person came, and with the camera on only for a tap on video`() {
        GroupCallOrigin.entries.forEach { origin ->
            listOf(false, true).forEach { video ->
                val m = GroupCallManager { now }
                m.handle(GroupCallEvent.Join(liveCall(callId), ourDid, roster, origin, video))
                m.handle(GroupCallEvent.Granted(1))
                m.handle(GroupCallEvent.MediaConnected)
                assertEquals("$origin", listOf(GroupCallEffect.SetMicrophone(true)), takeEffects(m).filterIsInstance<GroupCallEffect.SetMicrophone>())
                assertEquals("$origin, video $video", video, m.state.value.self.cameraOn)
            }
        }
    }

    private fun started() = GroupCallManager { now }.apply {
        handle(GroupCallEvent.Start(start, ourDid, roster))
        handle(GroupCallEvent.Opened(1))
        handle(GroupCallEvent.Granted(2))
        handle(GroupCallEvent.MediaConnected)
        drainEffects()
    }

    private fun joined(origin: GroupCallOrigin) = GroupCallManager { now }.apply {
        handle(GroupCallEvent.Join(liveCall(callId), ourDid, roster, origin))
        handle(GroupCallEvent.Granted(1))
        handle(GroupCallEvent.MediaConnected)
        drainEffects()
    }

    @Test
    fun `should end a joined call nobody is in, and start one in its place only for a tap on a call button`() {
        val ended = listOf(GroupCallEffect.Disconnect(callId), GroupCallEffect.AnnounceEnd("g1", callId))
        listOf(
            Triple(GroupCallOrigin.CALL_BUTTON, 8_000L, ended + GroupCallEffect.StartInstead(callId, "g1")),
            Triple(GroupCallOrigin.STRIP, 20_000L, ended),
            Triple(GroupCallOrigin.RING, 20_000L, ended),
        ).forEach { (origin, after, expected) ->
            val m = joined(origin)
            m.handle(GroupCallEvent.SetMuted(true))
            takeEffects(m)

            now += after - 1
            m.handle(GroupCallEvent.Tick)
            assertEquals("$origin, too early", GroupCallPhase.ACTIVE, m.state.value.phase)
            now += 1
            m.handle(GroupCallEvent.Tick)

            assertEquals("$origin", expected, takeEffects(m))
            val replaced = origin == GroupCallOrigin.CALL_BUTTON
            assertEquals("$origin", if (replaced) GroupCallPhase.JOINING else GroupCallPhase.ENDED, m.state.value.phase)
            assertEquals("$origin", if (replaced) null else GroupCallFailure.GONE, m.state.value.failure)
        }
    }

    @Test
    fun `should leave a room where nobody proves themself after thirty seconds, hidden and unannounced`() {
        val silent = GroupCallEvent.StrangerJoined("pid-new")
        val bobHere = GroupCallEvent.RemoteJoined("pid-bob")
        val leftUnproven = listOf(GroupCallEffect.Disconnect(callId), GroupCallEffect.Hide(callId))
        val leftEmpty = listOf(GroupCallEffect.Disconnect(callId), GroupCallEffect.AnnounceEnd("g1", callId))
        val own = GroupCallEvent.OwnJoined("pid-own")
        class Case(val name: String, val origin: GroupCallOrigin?, val events: List<Pair<Long, GroupCallEvent>>, val leftAt: Long?, val how: List<GroupCallEffect> = emptyList())
        listOf(
            Case("a member proves at 4 s, leaves at 10 s", GroupCallOrigin.STRIP, listOf(1L to bobHere, 4_000L to GroupCallEvent.Proven("pid-bob", bob), 10_000L to GroupCallEvent.RemoteLeft("pid-bob")), null),
            Case("a member proves at 29 s", GroupCallOrigin.STRIP, listOf(1L to bobHere, 29_000L to GroupCallEvent.Proven("pid-bob", bob)), null),
            Case("one silent pid the whole time", GroupCallOrigin.STRIP, listOf(0L to silent), 30_000, leftUnproven),
            Case(
                "one silent pid the whole time, after a call button",
                GroupCallOrigin.CALL_BUTTON,
                listOf(0L to silent),
                30_000,
                leftUnproven + GroupCallEffect.StartInstead(callId, "g1"),
            ),
            Case(
                "silent pids that change every 15 s",
                GroupCallOrigin.STRIP,
                listOf(0L to bobHere, 15_000L to GroupCallEvent.RemoteJoined("pid-2"), 15_000L to GroupCallEvent.RemoteLeft("pid-bob")),
                30_000,
                leftUnproven,
            ),
            Case("nobody at all", GroupCallOrigin.STRIP, emptyList(), 20_000, leftEmpty),
            Case("only our own other device", GroupCallOrigin.STRIP, listOf(0L to own), null),
            Case("only our own other device, after a call button", GroupCallOrigin.CALL_BUTTON, listOf(0L to own), null),
            Case("our own other device leaves at 40 s, room empty", GroupCallOrigin.STRIP, listOf(0L to own, 40_000L to GroupCallEvent.RemoteLeft("pid-own")), 60_000, leftEmpty),
            Case("silent pid leaves at 5 s, room empty", GroupCallOrigin.STRIP, listOf(0L to silent, 5_000L to GroupCallEvent.RemoteLeft("pid-new")), 25_000, leftEmpty),
            Case("silent pid leaves at 12 s, room empty", GroupCallOrigin.STRIP, listOf(0L to silent, 12_000L to GroupCallEvent.RemoteLeft("pid-new")), 30_000, leftUnproven),
            Case(
                "reconnect at 25 s, silent pid still there",
                GroupCallOrigin.STRIP,
                listOf(0L to silent, 24_000L to GroupCallEvent.MediaReconnecting, 25_000L to GroupCallEvent.MediaReconnected),
                55_000,
                leftUnproven,
            ),
            Case("starter with a silent pid", null, listOf(0L to silent), null),
            Case("end received, only silent pids in the room", GroupCallOrigin.STRIP, listOf(0L to silent, 5_000L to GroupCallEvent.EndSeen(callId)), 30_000, leftUnproven),
            Case(
                "end received, then the room empties",
                GroupCallOrigin.STRIP,
                listOf(0L to silent, 5_000L to GroupCallEvent.EndSeen(callId), 9_000L to GroupCallEvent.RemoteLeft("pid-new")),
                9_000,
                listOf(GroupCallEffect.Disconnect(callId)),
            ),
        ).forEach { case ->
            val m = if (case.origin == null) started() else joined(case.origin)
            val begun = now
            var leftAt: Long? = null
            for (at in 0L..90_000L step 1_000) {
                now = begun + at
                case.events.filter { it.first in (at - 999)..at }.forEach { m.handle(it.second) }
                m.handle(GroupCallEvent.Tick)
                if (leftAt == null && m.state.value.phase != GroupCallPhase.ACTIVE && m.state.value.phase != GroupCallPhase.RECONNECTING) leftAt = at
            }
            assertEquals(case.name, case.leftAt, leftAt)
            assertEquals(case.name, case.how, takeEffects(m).filterNot { it is GroupCallEffect.Rekey })
        }
    }

    @Test
    fun `a linked device waits past thirty seconds while a member it asked is in the room, says so, and leaves at five minutes`() {
        val carol = "did:peer:2.carol"
        val here = GroupCallEvent.RemoteJoined("pid-bob")
        val asked = GroupCallEvent.Asked("pid-bob", bob)
        val left = listOf(GroupCallEffect.Disconnect(callId), GroupCallEffect.Hide(callId))
        val leftEmpty = listOf(GroupCallEffect.Disconnect(callId), GroupCallEffect.AnnounceEnd("g1", callId))
        class Case(val name: String, val events: List<Pair<Long, GroupCallEvent>>, val leftAt: Long?, val line: List<Pair<Long, String?>>, val how: List<GroupCallEffect> = left)
        listOf(
            Case("the member stays silent", listOf(0L to here, 0L to asked), 300_000, listOf(29_000L to null, 30_000L to "Bob", 299_000L to "Bob")),
            Case("asked again later, counted from the first ask", listOf(0L to here, 0L to asked, 20_000L to asked), 300_000, listOf(30_000L to "Bob")),
            Case("asked late, the line comes thirty seconds after", listOf(0L to here, 10_000L to asked), 300_000, listOf(39_000L to null, 40_000L to "Bob")),
            Case("the member leaves", listOf(0L to here, 0L to asked, 100_000L to GroupCallEvent.RemoteLeft("pid-bob")), 120_000, listOf(99_000L to "Bob"), leftEmpty),
            Case(
                "the member reconnects under a new pseudonym and is asked again",
                listOf(
                    0L to here,
                    0L to asked,
                    100_000L to GroupCallEvent.RemoteLeft("pid-bob"),
                    110_000L to GroupCallEvent.RemoteJoined("pid-bob-again"),
                    110_000L to GroupCallEvent.Asked("pid-bob-again", bob),
                ),
                300_000,
                listOf(99_000L to "Bob", 139_000L to null, 140_000L to "Bob"),
            ),
            Case("the member proves at 100 s", listOf(0L to here, 0L to asked, 100_000L to GroupCallEvent.Proven("pid-bob", bob)), null, listOf(99_000L to "Bob", 100_000L to null)),
            Case(
                "another seat of the member proves, and the line never comes back",
                listOf(
                    0L to here,
                    0L to asked,
                    0L to GroupCallEvent.RemoteJoined("pid-bob-desktop"),
                    40_000L to GroupCallEvent.Proven("pid-bob-desktop", bob, "did:peer:2.bob-desktop"),
                    50_000L to GroupCallEvent.RemoteLeft("pid-bob-desktop"),
                ),
                null,
                listOf(39_000L to "Bob", 40_000L to null, 60_000L to null),
            ),
            Case(
                "another member proves",
                listOf(0L to here, 0L to asked, 0L to GroupCallEvent.RemoteJoined("pid-carol"), 5_000L to GroupCallEvent.Proven("pid-carol", carol)),
                null,
                listOf(30_000L to "Bob", 400_000L to "Bob"),
            ),
            Case("an ask of a seat that is not in the room", listOf(0L to asked, 0L to GroupCallEvent.StrangerJoined("pid-new")), 30_000, listOf(29_000L to null)),
        ).forEach { case ->
            val m = joined(GroupCallOrigin.STRIP)
            val begun = now
            var leftAt: Long? = null
            val line = HashMap<Long, String?>()
            for (at in 0L..400_000L step 1_000) {
                now = begun + at
                case.events.filter { it.first == at }.forEach { m.handle(it.second) }
                m.handle(GroupCallEvent.Tick)
                line[at] = m.state.value.needsUpdate?.name
                if (leftAt == null && m.state.value.phase != GroupCallPhase.ACTIVE) leftAt = at
            }
            assertEquals(case.name, case.leftAt, leftAt)
            assertEquals(case.name, case.line, case.line.map { it.first to line[it.first] })
            assertEquals(case.name, if (case.leftAt == null) emptyList<GroupCallEffect>() else case.how, takeEffects(m))
        }
    }

    @Test
    fun `should print no DID for the events that name a member`() {
        listOf(
            GroupCallEvent.Proven("pid-bob", bob, "did:peer:2.bob-desktop"),
            GroupCallEvent.Asked("pid-bob", bob),
            GroupCallEvent.Start(start, ourDid, roster),
            GroupCallEvent.Join(liveCall(callId), ourDid, roster, GroupCallOrigin.STRIP),
            GroupCallEvent.Roster(roster),
            GroupCallEffect.OpenRoom(1, ourDid, callId),
            GroupCallKeys.Result.Proven("pid-bob", bob, "did:peer:2.bob-desktop"),
            GroupCallKeys.Result.Needed("pid-bob", bob),
            GroupCallKeyPlan.Event.PeerPresent("pid-bob", bob, 0),
            GroupCallKeyPlan.Event.PeerJoined("pid-bob", bob, 0),
            GroupCallKeyPlan.Event.Mapped("pid-bob", bob, 0),
            GroupCallKeyPlan.Event.KeyReceived("pid-bob", bob, 0),
            GroupCallKeyPlan.Event.NeedReceived("pid-bob", bob, 0),
        ).forEach {
            assertFalse("$it", "did:" in it.toString())
        }
    }

    @Test
    fun `should show the second device of a member as another device`() {
        val m = joined(GroupCallOrigin.STRIP)
        listOf("pid-bob" to bob, "pid-bob-desktop" to "did:peer:2.bob-desktop").forEach { (pid, seat) ->
            m.handle(GroupCallEvent.RemoteJoined(pid))
            m.handle(GroupCallEvent.Proven(pid, bob, seat))
        }
        assertEquals(listOf("pid-bob" to false, "pid-bob-desktop" to true), m.state.value.participants.map { it.pid to it.otherDevice })

        // The one that speaks moves up and keeps its name
        m.handle(GroupCallEvent.Speakers(setOf("pid-bob-desktop")))
        assertEquals(listOf("pid-bob-desktop" to true, "pid-bob" to false), m.state.value.participants.map { it.pid to it.otherDevice })
    }

    @Test
    fun `should say that a call is over after everything its end asks for, and once`() {
        val m = joined(GroupCallOrigin.STRIP)

        repeat(2) { m.handle(GroupCallEvent.HangUp) }

        assertEquals(listOf(GroupCallEffect.Disconnect(callId), GroupCallEffect.AnnounceEnd("g1", callId), GroupCallEffect.Concluded), m.drainEffects())
    }

    @Test
    fun `should leave a call it is alone in, unannounced, once a member said it is over, and stay with anyone in the room`() {
        val end = GroupCallEvent.EndSeen(callId)
        val bobCame = listOf(GroupCallEvent.RemoteJoined("pid-bob"), GroupCallEvent.Proven("pid-bob", bob))
        val gone = listOf(GroupCallEffect.Disconnect(callId))
        val replaced = gone + GroupCallEffect.StartInstead(callId, "g1")
        class Case(val name: String, val origin: GroupCallOrigin, val events: List<GroupCallEvent>, val left: List<GroupCallEffect>?)
        listOf(
            Case("alone", GroupCallOrigin.STRIP, listOf(end), gone),
            Case("alone after a call button", GroupCallOrigin.CALL_BUTTON, listOf(end), replaced),
            Case("alone after a member left", GroupCallOrigin.CALL_BUTTON, bobCame + GroupCallEvent.RemoteLeft("pid-bob") + end, gone),
            Case("another call", GroupCallOrigin.STRIP, listOf(GroupCallEvent.EndSeen("other")), null),
            Case("someone not proven yet", GroupCallOrigin.STRIP, listOf(GroupCallEvent.RemoteJoined("pid-bob"), end), null),
            Case("someone not on the roster", GroupCallOrigin.STRIP, listOf(GroupCallEvent.StrangerJoined("pid-new"), end), null),
            Case("not back yet", GroupCallOrigin.STRIP, listOf(GroupCallEvent.MediaReconnecting, end), null),
            Case("back alone", GroupCallOrigin.STRIP, listOf(GroupCallEvent.MediaReconnecting, end, GroupCallEvent.MediaReconnected), gone),
            Case("in a new seat, alone", GroupCallOrigin.STRIP, bobCame + GroupCallEvent.MediaDropped(GroupCallFailure.UNAVAILABLE) + end + GroupCallEvent.MediaConnected, gone),
            Case("in a new seat, with others", GroupCallOrigin.STRIP, listOf(GroupCallEvent.MediaDropped(GroupCallFailure.UNAVAILABLE), end) + bobCame + GroupCallEvent.MediaConnected, null),
        ).forEach { case ->
            val m = joined(case.origin)
            case.events.forEach(m::handle)

            val left = takeEffects(m).filter { it is GroupCallEffect.Disconnect || it is GroupCallEffect.AnnounceEnd || it is GroupCallEffect.StartInstead }
            assertEquals(case.name, case.left.orEmpty(), left)
            assertEquals(case.name, if (case.left == gone) GroupCallFailure.GONE else null, m.state.value.failure)
        }
    }

    @Test
    fun `should wait again from the moment the last one who proved nothing left`() {
        val m = joined(GroupCallOrigin.CALL_BUTTON)
        m.handle(GroupCallEvent.RemoteJoined("pid-bob"))
        now += 15_000
        m.handle(GroupCallEvent.RemoteLeft("pid-bob"))

        listOf(7_999L to GroupCallPhase.ACTIVE, 1L to GroupCallPhase.JOINING).forEach { (more, phase) ->
            now += more
            m.handle(GroupCallEvent.Tick)
            assertEquals(phase, m.state.value.phase)
        }
    }

    @Test
    fun `should not say a call ended while the others are most likely still in the room we lost`() {
        listOf(true to emptyList(), false to listOf(GroupCallEffect.AnnounceEnd("g1", callId))).forEach { (others, told) ->
            val m = joined(GroupCallOrigin.STRIP)
            if (others) m.handle(GroupCallEvent.RemoteJoined("pid-bob"))
            m.handle(GroupCallEvent.MediaDropped(GroupCallFailure.UNAVAILABLE))
            takeEffects(m)

            m.handle(GroupCallEvent.HangUp)

            assertEquals("others: $others", told, takeEffects(m).filterIsInstance<GroupCallEffect.AnnounceEnd>())
        }
    }

    @Test
    fun `should not take the starter's own new room for an ended call`() {
        handle(GroupCallEvent.Start(start, ourDid, roster))
        handle(GroupCallEvent.Opened(1))

        handle(GroupCallEvent.JoinFailed(2, GroupCallFailure.GONE))

        assertEquals(GroupCallFailure.UNAVAILABLE, manager.state.value.failure)
    }

    @Test
    fun `should ask for a seat again after each one that got no answer until the window ends, and after three more whose room was lost no longer`() {
        val unanswered = { token: Int -> listOf(GroupCallEvent.JoinFailed(token, GroupCallFailure.UNAVAILABLE)) }
        val lost = { token: Int -> listOf(GroupCallEvent.Granted(token)) + List(2) { GroupCallEvent.MediaDropped(GroupCallFailure.UNAVAILABLE) } }
        val lostAtOnce = { token: Int -> listOf(GroupCallEvent.Granted(token), GroupCallEvent.MediaConnected, GroupCallEvent.MediaDropped(GroupCallFailure.UNAVAILABLE)) }
        class Case(val name: String, val asked: List<Long>, val endsAt: Long, val fails: (Int) -> List<GroupCallEvent>)
        listOf(
            Case("no answer", listOf(0, 1, 3, 6, 9, 12, 15, 18, 21, 24, 27), endsAt = 30, unanswered),
            Case("the room does not connect, said twice", listOf(0, 1, 3, 6), endsAt = 6, lost),
            Case("the room connects and is gone again", listOf(0, 1, 3, 6), endsAt = 6, lostAtOnce),
            Case("one or the other", listOf(0, 1, 3, 6, 9, 12, 15), endsAt = 15) { if (it % 2 == 0) unanswered(it) else lost(it) },
        ).forEach { case ->
            val m = GroupCallManager { now }
            val began = now
            m.handle(GroupCallEvent.Join(liveCall(callId), ourDid, roster, GroupCallOrigin.RING))
            val asked = mutableListOf(0L)
            case.fails(1).forEach(m::handle)
            takeEffects(m)

            while (m.state.value.isEngaged && now - began < 60_000) {
                now += 1_000
                m.handle(GroupCallEvent.Tick)
                takeEffects(m).filterIsInstance<GroupCallEffect.RequestJoin>().forEach {
                    asked += (now - began) / 1_000
                    case.fails(it.token).forEach(m::handle)
                }
            }

            assertEquals(case.name, case.asked, asked)
            assertEquals(case.name, case.endsAt, (now - began) / 1_000)
            assertEquals(case.name, GroupCallFailure.UNAVAILABLE, m.state.value.failure)
        }
    }

    @Test
    fun `should end a join at once when it is refused, its media may not run, or the person hangs up`() {
        val refusals = listOf(GroupCallFailure.GONE, GroupCallFailure.RATE_LIMITED, GroupCallFailure.NEEDS_SUBSCRIPTION).map { GroupCallEvent.JoinFailed(1, it) to it }
        for ((event, failure) in refusals + (GroupCallEvent.MediaDropped(GroupCallFailure.MEDIA) to GroupCallFailure.MEDIA) + (GroupCallEvent.HangUp to null)) {
            val m = GroupCallManager { now }
            m.handle(GroupCallEvent.Join(liveCall(callId), ourDid, roster, GroupCallOrigin.RING))

            m.handle(event)

            assertEquals("$event", GroupCallPhase.ENDED, m.state.value.phase)
            assertEquals("$event", failure, m.state.value.failure)
        }
    }

    @Test
    fun `should refuse a second call while one is live`() {
        // Given
        connected()

        // When / Then
        assertFalse(handle(GroupCallEvent.Join(liveCall(lowerId), ourDid, roster, GroupCallOrigin.STRIP)))
    }

    @Test
    fun `should show a participant only after its key proved it`() {
        // Given
        connected()
        handle(GroupCallEvent.RemoteJoined("pid-bob"))

        // When / Then
        assertTrue(manager.state.value.participants.isEmpty())
        handle(GroupCallEvent.Proven("pid-bob", bob))
        assertEquals(listOf(bob), manager.state.value.participants.map { it.memberDid })
    }

    @Test
    fun `should show a participant that proves itself after 40 s`() {
        // Given
        connected()
        handle(GroupCallEvent.RemoteJoined("pid-bob"))

        // When
        now += 40_000
        handle(GroupCallEvent.Tick)
        handle(GroupCallEvent.Proven("pid-bob", bob))

        // Then
        assertEquals(listOf(bob), manager.state.value.participants.map { it.memberDid })
    }

    @Test
    fun `should show a member once when it returns under a new pseudonym`() {
        // Given
        connected()
        handle(GroupCallEvent.RemoteJoined("pid-1"))
        handle(GroupCallEvent.Proven("pid-1", bob))

        // When
        handle(GroupCallEvent.RemoteJoined("pid-2"))
        handle(GroupCallEvent.Proven("pid-2", bob))

        // Then
        assertEquals(1, manager.state.value.participants.size)
    }

    @Test
    fun `should tell the group the call ended only when nobody is left`() {
        // Given
        // Someone we have no proof of is in the call as well: a linked device proves nobody, and its hang-up must not end their call
        val cases = listOf("a proven member" to false, "a member with no proof" to false, "nobody" to true)

        // When / Then
        cases.forEach { (left, announced) ->
            effects.clear()
            val m = GroupCallManager { now }
            fun h(e: GroupCallEvent) = m.handle(e)
            h(GroupCallEvent.Start(start, ourDid, roster))
            h(GroupCallEvent.Opened(1))
            h(GroupCallEvent.Granted(2))
            h(GroupCallEvent.MediaConnected)
            if (left != "nobody") h(GroupCallEvent.RemoteJoined("pid-bob"))
            if (left == "a proven member") h(GroupCallEvent.Proven("pid-bob", bob))

            h(GroupCallEvent.HangUp)

            val all = takeEffects(m)
            assertEquals(left, announced, all.any { it is GroupCallEffect.AnnounceEnd })
            assertTrue(all.contains(GroupCallEffect.Disconnect(callId)))
        }
    }

    @Test
    fun `should announce nothing when the starter leaves or is removed before its media connected`() {
        // Given
        val cases = listOf("hang up" to GroupCallEvent.HangUp, "removed" to GroupCallEvent.Removed)

        // When / Then
        cases.forEach { (why, event) ->
            effects.clear()
            handle(GroupCallEvent.Start(start, ourDid, roster))
            handle(GroupCallEvent.Opened(1))
            handle(GroupCallEvent.Granted(2))

            handle(event)

            assertTrue(why, effects.none { it is GroupCallEffect.AnnounceStart || it is GroupCallEffect.AnnounceEnd })
            assertEquals(why, GroupCallPhase.ENDED, manager.state.value.phase)
            handle(GroupCallEvent.Dismissed)
        }
    }

    @Test
    fun `should end without telling anyone when we are removed from the group during the call`() {
        // Given
        connected()

        // When
        handle(GroupCallEvent.Removed)

        // Then
        assertEquals(listOf(GroupCallEffect.Disconnect(callId)), effects)
        assertEquals(GroupCallPhase.ENDED, manager.state.value.phase)
    }

    @Test
    fun `should end with the failure when the room cannot be opened`() {
        // Given
        handle(GroupCallEvent.Start(start, ourDid, roster))

        // When
        handle(GroupCallEvent.OpenFailed(1, GroupCallFailure.NEEDS_SUBSCRIPTION))

        // Then
        assertEquals(GroupCallPhase.ENDED, manager.state.value.phase)
        assertEquals(GroupCallFailure.NEEDS_SUBSCRIPTION, manager.state.value.failure)
        assertFalse(effects.any { it is GroupCallEffect.AnnounceStart || it is GroupCallEffect.AnnounceEnd })
    }

    @Test
    fun `should ask for a new seat after a drop, at once only when the call had been up for a while, and give up after the window`() {
        for ((up, waits) in listOf(29_999L to 1_000L, 30_000L to 0L)) {
            val m = started()
            now += up
            repeat(2) { m.handle(GroupCallEvent.MediaDropped(GroupCallFailure.UNAVAILABLE)) }
            val droppedAt = now

            assertEquals("up $up", GroupCallPhase.RECONNECTING, m.state.value.phase)
            assertEquals("up $up", if (waits == 0L) 1 else 0, takeEffects(m).filterIsInstance<GroupCallEffect.RequestJoin>().size)
            now += 1_000
            m.handle(GroupCallEvent.Tick)
            assertEquals("up $up", if (waits == 0L) 0 else 1, takeEffects(m).filterIsInstance<GroupCallEffect.RequestJoin>().size)

            now = droppedAt + GroupCallManager.RECONNECT_WINDOW_MS
            m.handle(GroupCallEvent.Tick)
            assertEquals("up $up", GroupCallPhase.ENDED, m.state.value.phase)
            assertEquals("up $up", GroupCallFailure.UNAVAILABLE, m.state.value.failure)
        }
    }

    @Test
    fun `should end at once when the relay guard fails`() {
        // Given
        connected()

        // When
        handle(GroupCallEvent.MediaDropped(GroupCallFailure.MEDIA))

        // Then
        assertEquals(GroupCallPhase.ENDED, manager.state.value.phase)
        assertEquals(GroupCallFailure.MEDIA, manager.state.value.failure)
    }

    @Test
    fun `should give way to a lower start of the group only while its own start is young and nobody else is in it`() {
        data class Case(val case: String, val connect: Boolean, val ageMs: Long, val someone: Boolean, val other: GroupCall, val moves: Boolean, val announcesEnd: Boolean, val own: Boolean = false)
        val lower = liveCall(lowerId)
        listOf(
            Case("connected, alone, 14 s old", connect = true, ageMs = 14_999, someone = false, other = lower, moves = true, announcesEnd = true),
            Case("not connected yet: our start never went out", connect = false, ageMs = 1_000, someone = false, other = lower, moves = true, announcesEnd = false),
            Case("15 s old", connect = true, ageMs = GroupCallManager.OWN_START_MOVE_MS, someone = false, other = lower, moves = false, announcesEnd = false),
            Case("someone is in our room, proven or not", connect = true, ageMs = 1_000, someone = true, other = lower, moves = false, announcesEnd = false),
            Case("only our own other device is in our room", connect = true, ageMs = 1_000, someone = false, other = lower, moves = true, announcesEnd = false, own = true),
            Case("a higher call id", connect = true, ageMs = 1_000, someone = false, other = liveCall("ffffffff-2f4f-4a52-8f47-3a6d6d1d7a10"), moves = false, announcesEnd = false),
            Case("another group", connect = true, ageMs = 1_000, someone = false, other = GroupCall(lowerId, "g2", bob, GroupCallMedia.AUDIO, GroupCallStatus.LIVE, secret, 0, 0, null, ownStart = false, joinedAtMs = null), moves = false, announcesEnd = false),
        ).forEach { case ->
            val m = GroupCallManager { now }
            val begun = now
            m.handle(GroupCallEvent.Start(start, ourDid, roster))
            if (case.connect) {
                m.handle(GroupCallEvent.Opened(1))
                m.handle(GroupCallEvent.Granted(2))
                m.handle(GroupCallEvent.MediaConnected)
            }
            if (case.someone) m.handle(GroupCallEvent.RemoteJoined("pid-bob"))
            if (case.own) m.handle(GroupCallEvent.OwnJoined("pid-own"))
            takeEffects(m)
            // Its room was looked at meanwhile
            now = begun + 20_000

            m.handle(GroupCallEvent.LowerCallSeen(case.other, seenAtMs = begun + case.ageMs))

            val all = takeEffects(m)
            assertEquals(case.case, case.moves, all.contains(GroupCallEffect.JoinLower(case.other, muted = false)))
            assertEquals(case.case, case.announcesEnd, all.any { it is GroupCallEffect.AnnounceEnd })
            assertEquals(case.case, case.moves, m.state.value.phase == GroupCallPhase.ENDED)
            now = begun
        }
    }

    private fun withProvenRemote(pid: String = "pid-bob", did: String = bob) {
        handle(GroupCallEvent.RemoteJoined(pid))
        handle(GroupCallEvent.Proven(pid, did))
    }

    @Test
    fun `should publish our screen and say so, then stop it`() {
        // Given
        connected()

        // When
        handle(GroupCallEvent.SetScreenShare("screen-1"))
        val sharing = manager.state.value.self.sharingScreen
        handle(GroupCallEvent.SetScreenShare(null))

        // Then
        assertEquals(listOf(GroupCallEffect.SetScreenShare("screen-1"), GroupCallEffect.SetScreenShare(null)), effects)
        assertTrue(sharing)
        assertFalse(manager.state.value.self.sharingScreen)
    }

    @Test
    fun `should not share a screen before the media is connected`() {
        // Given
        handle(GroupCallEvent.Start(start, ourDid, roster))
        effects.clear()

        // When
        handle(GroupCallEvent.SetScreenShare("screen-1"))

        // Then
        assertTrue(effects.isEmpty())
        assertFalse(manager.state.value.self.sharingScreen)
    }

    @Test
    fun `should show the screen of the one participant who shares`() {
        // Given
        connected()
        withProvenRemote()

        // When
        handle(GroupCallEvent.RemoteScreen("pid-bob", sharing = true))
        val shown = manager.state.value.screenSharer
        handle(GroupCallEvent.RemoteScreen("pid-bob", sharing = false))

        // Then
        assertEquals("pid-bob", shown)
        assertEquals(null, manager.state.value.screenSharer)
    }

    @Test
    fun `should replace the sharer when another starts, and show none after the last one leaves`() {
        // Given
        connected()
        withProvenRemote()
        withProvenRemote("pid-carol", "did:peer:2.carol")
        handle(GroupCallEvent.RemoteScreen("pid-bob", sharing = true))

        // When
        handle(GroupCallEvent.RemoteScreen("pid-carol", sharing = true))
        val replaced = manager.state.value.screenSharer
        handle(GroupCallEvent.RemoteLeft("pid-carol"))

        // Then
        assertEquals("pid-carol", replaced)
        assertEquals(null, manager.state.value.screenSharer)
    }

    @Test
    fun `should show no screen of a participant that is not proven`() {
        // Given
        connected()
        handle(GroupCallEvent.RemoteJoined("pid-bob"))

        // When
        handle(GroupCallEvent.RemoteScreen("pid-bob", sharing = true))

        // Then
        assertEquals(null, manager.state.value.screenSharer)
    }

    @Test
    fun `should stop our screen when another participant starts to share`() {
        // Given
        connected()
        withProvenRemote()
        handle(GroupCallEvent.SetScreenShare("screen-1"))
        effects.clear()

        // When
        handle(GroupCallEvent.RemoteScreen("pid-bob", sharing = true))

        // Then
        assertEquals(listOf<GroupCallEffect>(GroupCallEffect.SetScreenShare(null)), effects)
        assertFalse(manager.state.value.self.sharingScreen)
        assertEquals("pid-bob", manager.state.value.screenSharer)
    }

    @Test
    fun `should show that we no longer share and take the track down when the screen ends by itself`() {
        // Given
        connected()
        handle(GroupCallEvent.SetScreenShare("screen-1"))
        effects.clear()

        // When
        handle(GroupCallEvent.ScreenShareEnded)

        // Then
        assertFalse(manager.state.value.self.sharingScreen)
        assertEquals(listOf<GroupCallEffect>(GroupCallEffect.SetScreenShare(null)), effects)
    }
}

/** What the manager has queued so far, without waiting for more. */
/** What [manager] asked for, without the word that a call is over, which has a test of its own. */
private fun takeEffects(manager: GroupCallManager): List<GroupCallEffect> = manager.drainEffects().filterNot { it == GroupCallEffect.Concluded }
