package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * The state machine of one group call (`docs/protocols/group-calls.md`): events in, [GroupCallEffect]s out, no
 * clock but the one it is given, so every rule runs the same in a test as on the phone. One call at a time.
 *
 * - **Start.** The room is opened with the mediator and a seat is asked for; the group is told ([GroupCallEffect.AnnounceStart]) only
 *   once the starter's media has connected, so a peek of the room that follows the start finds someone in it, and a hang-up before
 *   that tells nobody anything. **Join** asks for a seat at once.
 * - **A seat** ([GroupCallEffect.RequestJoin]) is a new pseudonym every time. A seat that is refused as unknown
 *   ends the call. While joining, a request with no answer and a room that did not connect are tried again after [JOIN_RETRY_MS] for
 *   [JOIN_WINDOW_MS], and any other failure ends the call; after a drop every one is tried again for [RECONNECT_WINDOW_MS], and at once
 *   when the call had been up for [STEADY_MS].
 * - **Seats are few.** The mediator gives a room a fixed number for its whole life, so a call that lost the room of [SEATS] in a row, none
 *   of them up for [STEADY_MS], ends.
 * - **Participants** are shown only after [GroupCallEvent.Proven], whenever it comes. A member can be there on two devices, and is
 *   shown once for each, the later one as another device.
 * - **Our other devices** are never shown, but one that is in the room is somebody: a hang-up here does not end the call it is in.
 * - **An empty room.** A row can outlive its call, so a joiner who meets nobody for [GroupCallRules.EMPTY_ROOM_MS] or
 *   [GroupCallRules.EMPTY_ROOM_JOIN_MS] ends the call for everyone, and a tap on a call button gets a new one ([GroupCallEffect.StartInstead]).
 * - **A room where nobody proves themself.** A joiner no member has proved to in [GroupCallRules.NO_PROOF_MS] leaves it, whoever sits there:
 *   the call is hidden on this device and nothing is announced, since others may be in it.
 * - **A member who has to update.** An app from before device seats drops what a linked device sends. While the main device of a
 *   member we asked is in the room and nobody has proved, a linked device waits [GroupCallRules.NO_PROOF_ASKED_MS] from its first
 *   connection instead, and names the member after [GroupCallRules.OUTDATED_AFTER_MS] until a seat of theirs proves. The main device
 *   asks in vain for nothing of this kind.
 * - **A replacement.** While the runtime looks for a call of the group that began meanwhile, or starts one, the call stays in
 *   [GroupCallPhase.JOINING] with nothing of its room left, and a hang-up ends it all. A replacement is never replaced itself.
 * - **Microphone and camera.** Everyone starts and joins heard. The camera is on only when the person's own tap asked for video,
 *   and never by an event from outside.
 * - **Hang up** leaves; when no member is left in the room, proven or not, it tells the group the call ended.
 * - **Two starts at once.** A start of the same group with a lower call id that reaches a starter whose own call is younger than
 *   [OWN_START_MOVE_MS] and has no one else in it makes the starter leave its call and join that one. The end is announced only when
 *   our start already went out.
 *
 * @property atPhone whether the person has the call in front of them, asked when another would take the place of an empty one
 */
class GroupCallManager(private val atPhone: () -> Boolean = { true }, private val clock: () -> Long) {

    private val mutableState = MutableStateFlow(GroupCallState())
    val state: StateFlow<GroupCallState> = mutableState.asStateFlow()

    private val outgoing = Channel<GroupCallEffect>(Channel.UNLIMITED)
    val effects: Flow<GroupCallEffect> = outgoing.receiveAsFlow()

    private class Remote(val pid: String) {
        var memberDid: String? = null

        /** The DID the member's device sits under; [memberDid] is its root. */
        var seatDid: String? = null
        var proven = false
        var muted = false
        var camera = false
        var speaking = false
        var sharing = false
    }

    private class Ask(val memberDid: String, val at: Long)

    private class Session(val callId: String, val groupId: String, val ourDid: String, val video: Boolean, val origin: GroupCallOrigin?, var roster: Map<String, RosterEntry>) {
        /** Nobody's call was joined: it is our own. */
        val starter = origin == null
        var token = 0
        var opened = false
        var connectedAt: Long? = null
        var joinedMarked = false
        var deadline: Long? = null
        var retryAt: Long? = null

        /** The seats that came to nothing since the call was last up for [STEADY_MS]. */
        var failedSeats = 0

        /** The seats that were given since then. */
        var seats = 0

        /** The seat that was given last still has its room, connected or on its way there. */
        var seated = false

        /** When the room of this seat connected. */
        var upSince: Long? = null
        var begunAt: Long = 0
        var cameraOn = video
        var micMuted = false

        /** The pseudonyms in the room that belong to no one on the roster. */
        val strangers = HashSet<String>()

        /** The pseudonyms of our own account's other devices. */
        val siblings = HashSet<String>()

        /** A member proved to be in the call with us: from then on the call lasts until we leave it. */
        var met = false

        /** When a joiner who is alone in the room and has met nobody gives it up. */
        var emptyAt: Long? = null

        /** When a joiner nobody has proved to leaves, unless a member it asked is in the room. */
        var proofAt: Long? = null

        /** When it leaves even so. */
        var proofEndsAt: Long? = null

        /** The pseudonyms in the room that this linked device asked for a key, each the main device of a member. */
        val asked = LinkedHashMap<String, Ask>()

        /** The members one of whose seats has proved in this call. */
        val proved = HashSet<String>()

        /** Others were in the room when it was gone from under us, and are most likely still there. */
        var leftOthers = false

        /** The group was told that the call is over. */
        var over = false

        /** It took the place of a call nobody was in: one tap makes one replacement. */
        var replacement = false

        /** The room was left and another call is being looked for. */
        var replacing = false

        val alone get() = remotes.isEmpty() && strangers.isEmpty() && siblings.isEmpty()
        var front = true
        var sharingScreen = false
        val remotes = LinkedHashMap<String, Remote>()
    }

    private var session: Session? = null

    // Never reused, so an answer to a call we left cannot pass for one to the call that replaced it
    private var lastToken = 0
    private var phase = GroupCallPhase.IDLE
    private var failure: GroupCallFailure? = null
    private var route: com.nyx.nyxchat.domain.call.CallRoute? = null
    private var routes: Set<com.nyx.nyxchat.domain.call.CallRoute> = emptySet()

    /** The effects queued so far, taken without waiting; for tests that step the machine by hand. */
    internal fun drainEffects(): List<GroupCallEffect> = generateSequence { outgoing.tryReceive().getOrNull() }.toList()

    /** Handles [event]; true when it changed the call. */
    @Synchronized
    fun handle(event: GroupCallEvent): Boolean {
        val before = mutableState.value
        val changed = apply(event)
        publish()
        if (before.isEngaged && !mutableState.value.isEngaged) emit(GroupCallEffect.Concluded)
        return changed || mutableState.value != before
    }

    private fun apply(event: GroupCallEvent): Boolean = if (session?.replacing == true) replacing(event) else inCall(event)

    /** What counts while the room is left already: the person's own controls and what became of the search. */
    private fun replacing(event: GroupCallEvent): Boolean = when (event) {
        is GroupCallEvent.Start, is GroupCallEvent.Join, is GroupCallEvent.SetMuted, is GroupCallEvent.SetCamera, is GroupCallEvent.RouteChanged, GroupCallEvent.HangUp, GroupCallEvent.Removed -> inCall(event)
        is GroupCallEvent.NotReplaced -> event.callId == session?.callId && end(GroupCallFailure.GONE, tell = false)
        else -> false
    }

    private fun inCall(event: GroupCallEvent): Boolean = when (event) {
        is GroupCallEvent.Start -> start(event)
        is GroupCallEvent.Join -> join(event)
        is GroupCallEvent.NotReplaced -> false
        is GroupCallEvent.NotAnnounced -> notAnnounced(event.callId)
        is GroupCallEvent.Opened -> opened(event.token)
        is GroupCallEvent.OpenFailed -> if (current(event.token)) end(event.failure, tell = false) else false
        is GroupCallEvent.Granted -> granted(event.token)
        is GroupCallEvent.JoinFailed -> joinFailed(event)
        GroupCallEvent.MediaConnected -> connected()
        GroupCallEvent.MediaReconnecting -> if (phase == GroupCallPhase.ACTIVE) enter(GroupCallPhase.RECONNECTING) else false
        GroupCallEvent.MediaReconnected -> reconnected()
        is GroupCallEvent.MediaDropped -> dropped(event.failure)
        is GroupCallEvent.RemoteJoined -> session?.takeIf { phase.isLive() }?.let {
            it.strangers.remove(event.pid)
            it.remotes.getOrPut(event.pid) { Remote(event.pid) }
            true
        } ?: false
        is GroupCallEvent.StrangerJoined -> session?.takeIf { phase.isLive() }?.strangers?.add(event.pid) == true
        is GroupCallEvent.OwnJoined -> session?.takeIf { phase.isLive() }?.let {
            it.strangers.remove(event.pid)
            it.siblings.add(event.pid)
        } ?: false
        is GroupCallEvent.RemoteLeft -> remoteLeft(event.pid)
        is GroupCallEvent.RemoteScreen -> remoteScreen(event)
        is GroupCallEvent.SetScreenShare -> setScreenShare(event.sourceId)
        GroupCallEvent.ScreenShareEnded -> session?.takeIf { it.sharingScreen }?.let {
            it.sharingScreen = false
            emit(GroupCallEffect.SetScreenShare(null))
            true
        } ?: false
        is GroupCallEvent.RemoteState -> remote(event.pid)?.let { r ->
            event.muted?.let { r.muted = it }
            event.camera?.let { r.camera = it }
            true
        } ?: false
        is GroupCallEvent.Speakers -> {
            session?.remotes?.values?.forEach { it.speaking = it.pid in event.pids }
            session != null
        }
        is GroupCallEvent.Proven -> proven(event)
        is GroupCallEvent.Asked -> session?.takeIf { phase.isLive() && event.pid in it.remotes }?.let {
            it.asked.getOrPut(event.pid) { Ask(event.memberDid, clock()) }
            true
        } ?: false
        is GroupCallEvent.Roster -> session?.let {
            it.roster = event.roster
            true
        } ?: false
        is GroupCallEvent.LowerCallSeen -> lowerSeen(event.call, event.seenAtMs)
        is GroupCallEvent.EndSeen -> session?.takeIf { it.callId == event.callId && phase.isLive() }?.let {
            it.over = true
            leaveIfOver(it)
        } ?: false
        is GroupCallEvent.SetMuted -> setMuted(event.muted)
        is GroupCallEvent.SetCamera -> setCamera(event.on)
        GroupCallEvent.FlipCamera -> flip()
        is GroupCallEvent.RouteChanged -> {
            route = event.route
            routes = event.routes
            true
        }
        GroupCallEvent.HangUp -> end(null, tell = true)
        GroupCallEvent.Removed -> end(null, tell = false)
        GroupCallEvent.Dismissed -> dismiss()
        GroupCallEvent.Tick -> tick()
    }

    private fun start(event: GroupCallEvent.Start): Boolean {
        if (!mayBegin(event.replaces)) return false
        val s = Session(event.start.callId, event.start.groupId, event.ourDid, event.start.media == GroupCallMedia.VIDEO, origin = null, roster = event.roster)
        begin(s, event.replaces)
        emit(GroupCallEffect.OpenRoom(s.token, s.ourDid, s.callId))
        pendingStart = event.start
        return true
    }

    /** The start to announce once the starter's media has connected. */
    private var pendingStart: GroupCallStart? = null

    private fun join(event: GroupCallEvent.Join): Boolean {
        if (!mayBegin(event.replaces)) return false
        val call = event.call
        val s = Session(call.callId, call.groupId, event.ourDid, event.video, event.origin, event.roster)
        begin(s, event.replaces)
        emit(GroupCallEffect.RequestJoin(s.token, s.callId))
        return true
    }

    /** Nothing is on, or what is on still looks for its replacement and this is it. */
    private fun mayBegin(replaces: String?): Boolean = if (replaces == null) !phase.isLive() else session?.replacing == true && session?.callId == replaces && phase.isLive()

    private fun begin(s: Session, replaces: String?) {
        if (replaces != null) {
            s.replacement = true
            s.micMuted = session?.micMuted == true
            s.cameraOn = session?.cameraOn == true
        }
        session = s
        failure = null
        s.token = ++lastToken
        s.begunAt = clock()
        s.deadline = clock() + JOIN_WINDOW_MS
        phase = GroupCallPhase.JOINING
    }

    private fun opened(token: Int): Boolean {
        val s = session ?: return false
        if (!current(token) || s.opened) return false
        s.opened = true
        s.token = ++lastToken
        emit(GroupCallEffect.RequestJoin(s.token, s.callId))
        return true
    }

    private fun granted(token: Int): Boolean {
        val s = session ?: return false
        if (!current(token) || !phase.isLive()) return false
        s.retryAt = null
        s.seats++
        s.seated = true
        emit(GroupCallEffect.ConnectMedia(token, s.callId))
        return true
    }

    private fun notAnnounced(callId: String): Boolean {
        val s = session?.takeIf { it.callId == callId && phase.isLive() } ?: return false
        // Nobody was told, so nobody would ever come: the start that still waits is taken back
        emit(GroupCallEffect.AnnounceEnd(s.groupId, s.callId))
        return end(GroupCallFailure.NOT_READY, tell = false)
    }

    private fun joinFailed(event: GroupCallEvent.JoinFailed): Boolean {
        val s = session ?: return false
        if (!current(event.token)) return false
        if (phase == GroupCallPhase.RECONNECTING && event.failure != GroupCallFailure.GONE) {
            s.retryAt = clock() + RETRY_MS
            return true
        }
        if (phase == GroupCallPhase.JOINING && event.failure == GroupCallFailure.UNAVAILABLE) return seatFailed(s)
        // A room we have just opened cannot have ended: the mediator does not know it yet, or any more
        val ownRoom = s.starter && s.connectedAt == null && event.failure == GroupCallFailure.GONE
        return end(if (ownRoom) GroupCallFailure.UNAVAILABLE else event.failure, tell = false)
    }

    /** One lost packet, one bad circuit or one lost room is not the end of a call. */
    private fun seatFailed(s: Session): Boolean {
        s.retryAt = clock() + JOIN_RETRY_MS[s.failedSeats.coerceAtMost(JOIN_RETRY_MS.lastIndex)]
        s.failedSeats++
        return true
    }

    private fun connected(): Boolean {
        val s = session ?: return false
        if (phase != GroupCallPhase.JOINING && phase != GroupCallPhase.RECONNECTING) return false
        s.upSince = clock()
        val first = s.connectedAt == null
        if (first) {
            s.connectedAt = clock()
            pendingStart?.let { emit(GroupCallEffect.AnnounceStart(it)) }
            pendingStart = null
        }
        s.deadline = null
        s.leftOthers = false
        enter(GroupCallPhase.ACTIVE)
        waitForSomeone(s)
        waitForProof(s)
        emit(GroupCallEffect.SetMicrophone(!s.micMuted))
        emit(GroupCallEffect.SetCamera(s.cameraOn))
        if (!s.joinedMarked) {
            s.joinedMarked = true
            emit(GroupCallEffect.MarkJoined(s.callId))
        }
        if (!first) emit(GroupCallEffect.Rekey)
        leaveIfOver(s)
        return true
    }

    private fun reconnected(): Boolean {
        if (phase != GroupCallPhase.RECONNECTING) return false
        enter(GroupCallPhase.ACTIVE)
        session?.let {
            waitForSomeone(it)
            waitForProof(it)
        }
        emit(GroupCallEffect.Rekey)
        session?.let(::leaveIfOver)
        return true
    }

    /** Someone who left without ever proving themself may be all that was left of a call that is over, so the wait begins again. */
    private fun remoteLeft(pid: String): Boolean {
        val s = session ?: return false
        val known = s.remotes.remove(pid) != null
        val asked = s.asked.remove(pid) != null
        val own = s.siblings.remove(pid)
        if (!s.strangers.remove(pid) && !known && !own) return false
        // The wait for a proof did not run while our own device was there
        if (own) waitForProof(s)
        if (s.alone) waitForSomeone(s)
        if (asked) waitForReturn(s)
        if (s.alone) leaveIfOver(s)
        return true
    }

    /** Counted from our own connection, so the time a room takes to come back is not held against who is in it. */
    private fun waitForSomeone(s: Session) {
        s.emptyAt = when (s.origin) {
            null -> null
            GroupCallOrigin.CALL_BUTTON -> clock() + GroupCallRules.EMPTY_ROOM_MS
            GroupCallOrigin.STRIP, GroupCallOrigin.RING -> clock() + GroupCallRules.EMPTY_ROOM_JOIN_MS
        }
    }

    /** Counted from our own connection and from each return, whoever comes and goes meanwhile. A starter waits without end. */
    private fun waitForProof(s: Session) {
        s.proofAt = if (s.starter) null else clock() + GroupCallRules.NO_PROOF_MS
        // A room that comes back does not start the longer wait again
        if (s.proofEndsAt == null) s.proofEndsAt = clock() + GroupCallRules.NO_PROOF_ASKED_MS
    }

    /** A seat we asked for its key may only be reconnecting, so it gets the usual wait before we give the call up. */
    private fun waitForReturn(s: Session) {
        val until = clock() + GroupCallRules.EMPTY_ROOM_JOIN_MS
        s.proofAt = s.proofAt?.coerceAtLeast(until)
        s.emptyAt = s.emptyAt?.coerceAtLeast(until)
    }

    /** Alone in a call the group was told is over, nobody would ever come: every member's banner and Join are gone. */
    private fun leaveIfOver(s: Session): Boolean = s.over && s.alone && phase == GroupCallPhase.ACTIVE && leaveEmptyRoom(s, tell = false)

    /** We are the only one in the room, so an end we announce is true. */
    private fun leaveEmptyRoom(s: Session, tell: Boolean): Boolean {
        end(GroupCallFailure.GONE, tell)
        startInstead(s)
        return true
    }

    /** Someone may be in the room, so the call is only hidden here. */
    private fun leaveUnproven(s: Session): Boolean {
        end(GroupCallFailure.GONE, tell = false)
        emit(GroupCallEffect.Hide(s.callId))
        startInstead(s)
        return true
    }

    private fun startInstead(s: Session) {
        if (s.origin != GroupCallOrigin.CALL_BUTTON || s.met || s.replacement || !atPhone()) return
        s.replacing = true
        s.remotes.clear()
        s.strangers.clear()
        s.siblings.clear()
        s.asked.clear()
        s.connectedAt = null
        failure = null
        phase = GroupCallPhase.JOINING
        emit(GroupCallEffect.StartInstead(s.callId, s.groupId))
    }

    /** The room of the seat is gone, before or after it connected: another is asked for, under a new pseudonym. */
    private fun dropped(why: GroupCallFailure): Boolean {
        val s = session ?: return false
        if (why == GroupCallFailure.MEDIA) return end(why, tell = false)
        // A room can say twice that it is gone
        if (!phase.isLive() || !s.seated) return false
        s.seated = false
        val steady = s.upSince?.let { clock() - it >= STEADY_MS } == true
        s.upSince = null
        if (phase != GroupCallPhase.JOINING) {
            enter(GroupCallPhase.RECONNECTING)
            if (!s.alone) s.leftOthers = true
            s.remotes.clear()
            s.strangers.clear()
            s.siblings.clear()
            s.asked.clear()
            s.deadline = clock() + RECONNECT_WINDOW_MS
        }
        if (steady) {
            s.failedSeats = 0
            s.seats = 0
            return askAgain(s)
        }
        return if (s.seats >= SEATS) end(GroupCallFailure.UNAVAILABLE, tell = false) else seatFailed(s)
    }

    private fun askAgain(s: Session): Boolean {
        s.retryAt = null
        s.token = ++lastToken
        emit(GroupCallEffect.RequestJoin(s.token, s.callId))
        return true
    }

    private fun proven(event: GroupCallEvent.Proven): Boolean {
        val s = session ?: return false
        val r = s.remotes[event.pid] ?: return false
        r.memberDid = event.memberDid
        r.seatDid = event.seatDid
        r.proven = true
        s.met = true
        s.proved.add(event.memberDid)
        // The call goes on after all
        s.over = false
        // A device that came back under a new pseudonym is shown once: the older pseudonym is gone with its seat
        s.remotes.values.filter { it !== r && it.proven && it.seatDid == event.seatDid }.forEach { s.remotes.remove(it.pid) }
        return true
    }

    private fun lowerSeen(other: GroupCall, seenAtMs: Long): Boolean {
        val s = session ?: return false
        if (!s.starter || !phase.isLive() || other.groupId != s.groupId || other.callId >= s.callId) return false
        // Our own other device does not keep us here: it would hold this phone in the call with the higher id
        if (seenAtMs - s.begunAt >= OWN_START_MOVE_MS || s.remotes.isNotEmpty()) return false
        end(null, tell = true)
        emit(GroupCallEffect.JoinLower(other, s.micMuted))
        return true
    }

    private fun setMuted(muted: Boolean): Boolean {
        val s = session ?: return false
        if (!phase.isLive() || s.micMuted == muted) return false
        s.micMuted = muted
        if (phase == GroupCallPhase.ACTIVE) emit(GroupCallEffect.SetMicrophone(!muted))
        return true
    }

    private fun setCamera(on: Boolean): Boolean {
        val s = session ?: return false
        if (!phase.isLive() || s.cameraOn == on) return false
        s.cameraOn = on
        if (phase == GroupCallPhase.ACTIVE) emit(GroupCallEffect.SetCamera(on))
        return true
    }

    private fun setScreenShare(sourceId: String?): Boolean {
        val s = session ?: return false
        if (phase != GroupCallPhase.ACTIVE || s.sharingScreen == (sourceId != null)) return false
        s.sharingScreen = sourceId != null
        if (sourceId != null) s.remotes.values.forEach { it.sharing = false }
        emit(GroupCallEffect.SetScreenShare(sourceId))
        return true
    }

    /** The newest sharer holds the one screen: ours stops when another starts, and theirs when ours does. */
    private fun remoteScreen(event: GroupCallEvent.RemoteScreen): Boolean {
        val s = session ?: return false
        val remote = s.remotes[event.pid] ?: return false
        if (event.sharing) {
            s.remotes.values.forEach { it.sharing = false }
            if (s.sharingScreen) {
                s.sharingScreen = false
                emit(GroupCallEffect.SetScreenShare(null))
            }
        }
        remote.sharing = event.sharing
        return true
    }

    private fun flip(): Boolean {
        val s = session ?: return false
        if (phase != GroupCallPhase.ACTIVE || !s.cameraOn) return false
        s.front = !s.front
        emit(GroupCallEffect.FlipCamera)
        return true
    }

    private fun dismiss(): Boolean {
        if (phase != GroupCallPhase.ENDED) return false
        session = null
        failure = null
        phase = GroupCallPhase.IDLE
        return true
    }

    /**
     * Leaves the call. [tell] says the person hung up: the group is told it ended when nobody is left in it.
     * A call that failed tells nobody.
     */
    private fun end(why: GroupCallFailure?, tell: Boolean): Boolean {
        val s = session ?: return false
        if (!phase.isLive()) return false
        // The room was left, and its end told, when the search for a replacement began
        if (!s.replacing) emit(GroupCallEffect.Disconnect(s.callId))
        s.replacing = false
        // Only someone who was in the call can say it is over
        if (tell && s.connectedAt != null) {
            // Someone who never proved themself to us still counts: they may be in a call with the others
            if (s.alone && !s.leftOthers) {
                emit(GroupCallEffect.AnnounceEnd(s.groupId, s.callId))
                Logger.i(TAG, "group call: ended, last one out")
            } else {
                Logger.i(TAG, "group call: left, others remain")
            }
        }
        failure = why
        phase = GroupCallPhase.ENDED
        pendingStart = null
        return true
    }

    private fun tick(): Boolean {
        val s = session ?: return false
        val now = clock()
        when {
            phase == GroupCallPhase.ACTIVE && s.alone && !s.met && s.emptyAt?.let { now >= it } == true -> return leaveEmptyRoom(s, tell = true)
            phase == GroupCallPhase.ACTIVE && !s.met && s.siblings.isEmpty() && s.proofAt?.let { now >= it } == true && (s.asked.isEmpty() || now >= checkNotNull(s.proofEndsAt)) ->
                return leaveUnproven(s)
            phase == GroupCallPhase.JOINING || phase == GroupCallPhase.RECONNECTING -> {
                if (s.deadline?.let { now >= it } == true) return end(GroupCallFailure.UNAVAILABLE, tell = false)
                if (s.retryAt?.let { now >= it } == true) return askAgain(s)
            }
        }
        return false
    }

    private fun enter(next: GroupCallPhase): Boolean {
        if (phase == next) return false
        phase = next
        return true
    }

    private fun remote(pid: String): Remote? = session?.remotes?.get(pid)

    private fun current(token: Int): Boolean = session?.token == token

    private fun GroupCallPhase.isLive() = this == GroupCallPhase.JOINING || this == GroupCallPhase.ACTIVE || this == GroupCallPhase.RECONNECTING

    private fun emit(effect: GroupCallEffect) {
        outgoing.trySend(effect)
    }

    private fun publish() {
        val s = session
        mutableState.value = if (s == null) {
            GroupCallState(phase = phase, failure = failure)
        } else {
            val shown = HashSet<String>()
            val outdated = s.asked.values.firstOrNull { it.memberDid !in s.proved && clock() - it.at >= GroupCallRules.OUTDATED_AFTER_MS }?.memberDid
            GroupCallState(
                phase = phase,
                callId = s.callId,
                groupId = s.groupId,
                participants = s.remotes.values
                    .filter { it.proven }
                    .mapNotNull { r ->
                        val did = r.memberDid ?: return@mapNotNull null
                        val entry = s.roster[did]
                        val seed = entry?.chatId ?: entry?.firstDid ?: did
                        GroupCallParticipant(r.pid, did, entry?.name.orEmpty(), entry?.avatar, r.muted, r.camera, r.speaking, proven = true, seed = seed, otherDevice = !shown.add(did))
                    }
                    .sortedByDescending { it.speaking },
                self = GroupCallControls(muted = s.micMuted, cameraOn = s.cameraOn, frontCamera = s.front, route = route, routes = routes, sharingScreen = s.sharingScreen),
                failure = failure,
                video = s.video,
                connectedAtElapsedMs = s.connectedAt,
                screenSharer = s.remotes.values.firstOrNull { it.sharing && it.proven }?.pid,
                needsUpdate = outdated?.let { GroupCallOutdated(it, s.roster[it]?.name.orEmpty()) },
            )
        }
    }

    companion object {
        private const val TAG = "GroupCallManager"

        /** How long a start or a join may take before it is given up. */
        const val JOIN_WINDOW_MS = 30_000L

        /** How long a seat is asked for again after the media dropped. */
        const val RECONNECT_WINDOW_MS = 30_000L

        const val RETRY_MS = 5_000L

        /** The waits before each new seat of a join, the last one for all that follow. */
        private val JOIN_RETRY_MS = listOf(1_000L, 2_000L, 3_000L)

        /** The seats a call takes in a row whose rooms are lost: the first and three more. */
        private const val SEATS = 4

        /** A call that was up this long lost its room to a change of network, not to a media server that is down. */
        private const val STEADY_MS = 30_000L

        /** A start of ours this young, with no one else in it, gives way to a start of the same group with a lower call id. */
        const val OWN_START_MOVE_MS = 15_000L
    }
}
