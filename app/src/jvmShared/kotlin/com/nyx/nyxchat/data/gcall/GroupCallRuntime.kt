package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.CallEngagement
import com.nyx.nyxchat.data.call.CallSurface
import com.nyx.nyxchat.data.call.CallSystem
import com.nyx.nyxchat.data.call.GroupCallHooks
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.diag.DiagGroupJoin
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.auth.firstOrRefusal
import com.nyx.nyxchat.domain.call.CallClock
import com.nyx.nyxchat.domain.call.CallHandledHow
import com.nyx.nyxchat.domain.call.CallHandledSync
import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallEffect
import com.nyx.nyxchat.domain.gcall.GroupCallEvent
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallGatePort
import com.nyx.nyxchat.domain.gcall.GroupCallGrant
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallJoinResult
import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan
import com.nyx.nyxchat.domain.gcall.GroupCallManager
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallMediaEvent
import com.nyx.nyxchat.domain.gcall.GroupCallMediaPort
import com.nyx.nyxchat.domain.gcall.GroupCallOpenResult
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallPairCipher
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallSeats
import com.nyx.nyxchat.domain.gcall.GroupCallSightings
import com.nyx.nyxchat.domain.gcall.GroupCallStart
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.gcall.GroupCallVideo
import com.nyx.nyxchat.domain.gcall.PEEK_BUDGET_MS
import com.nyx.nyxchat.domain.gcall.RosterEntry
import com.nyx.nyxchat.domain.gcall.firstOnOf
import com.nyx.nyxchat.domain.gcall.openCalls
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one place a group call meets the rest of the app (`docs/protocols/group-calls.md`): it owns the [GroupCallManager], carries out its
 * effects on the mediator, the room, the control outbox and the key manager, and feeds what happens back as events.
 * One call at a time, and none while a 1:1 call holds the device.
 */
@Singleton
class GroupCallRuntime @Inject constructor(
    private val gate: GroupCallGatePort,
    private val calls: GroupCallRepository,
    private val outbox: dagger.Lazy<ControlOutboxRepository>,
    private val groups: dagger.Lazy<GroupRepository>,
    private val media: GroupCallMediaPort,
    override val video: GroupCallVideo,
    private val cipher: dagger.Lazy<GroupCallPairCipher>,
    private val engagement: CallEngagement,
    private val system: dagger.Lazy<CallSystem>,
    private val surface: dagger.Lazy<CallSurface>,
    private val monotonic: CallClock,
    private val mailboxes: dagger.Lazy<MailboxLinks>,
    private val routeStore: MediatorRouteStore,
    private val conversations: dagger.Lazy<ConversationDao>,
    private val sightings: GroupCallSightings,
    private val auth: dagger.Lazy<AuthenticationStateManager>,
    private val rings: dagger.Lazy<GroupRingSender>,
    private val session: dagger.Lazy<SessionUsableCheck>,
    private val seats: dagger.Lazy<GroupCallSeats>,
    control: MediatorControlClient,
    @ApplicationScope private val scope: CoroutineScope,
    private val handled: dagger.Lazy<CallHandledSync> = dagger.Lazy { CallHandledSync.None },
    private val introductions: dagger.Lazy<Introductions>? = null,
) : GroupCallController {
    private val manager = GroupCallManager(atPhone = { screenVisible && !auth.get().isLocked.value }, clock = monotonic::elapsedRealtimeMs)
    override val state: StateFlow<GroupCallState> = manager.state

    override val available: StateFlow<Boolean> = control.connection
        .map { it?.lists(MediatorFeature.GCALL) == true }
        .stateIn(scope, SharingStarted.Eagerly, false)

    private class Heard {
        var muted: Boolean? = null
        var camera: Boolean? = null
        var sharing = false
    }

    /**
     * @property root our DID in the group
     * @property seat the DID we sit under in the room: [root] on the main device, this device's own DID on a linked one
     * @property confirmed the person confirmed the IP sheet for this very call
     */
    private class Live(val call: GroupCall, val secret: ByteArray, var root: String, val seat: String, val confirmed: Boolean) {
        var pid: String? = null

        /** Our pseudonyms of earlier seats, which the SFU can keep in the room until it notices that they are gone. */
        val leftPids: MutableSet<String> = ConcurrentHashMap.newKeySet()
        var grant: GroupCallGrant? = null

        /** The requests for a seat that failed since the last one that was granted. */
        var failedJoins = 0
        var keys: GroupCallKeys? = null
        var held = false

        /** The members but us, by their group DID. */
        @Volatile
        var roster: Map<String, RosterEntry> = emptyMap()

        /** The seats those members may take, seat DID to root. */
        @Volatile
        var seats: Map<String, String> = emptyMap()

        /** The seats our own account may take besides ours. */
        @Volatile
        var siblings: Set<String> = emptySet()

        /** What each participant last said of its microphone, camera and screen, for a seat that is shown only later or again. */
        val heard = HashMap<String, Heard>()

        /** The participants that are seats of our own account, ours of an earlier run included: never keyed, never shown. */
        val own = LinkedHashSet<String>()

        /** The call holds its room's route, given back once when it ends. */
        var holdsRoom = false
        val keysLock = Mutex()
        var plan = GroupCallKeyPlan()

        /** The packets the plan decided on, sealed and sent in order once [keysLock] is released. */
        var sends: Channel<Outgoing>? = null

        /** Wakes the plan's timer when an event moved what is due next. */
        val planWake = Channel<Unit>(Channel.CONFLATED)

        /** The participants whose pseudonym belongs to a member of the roster. */
        val present = LinkedHashSet<String>()

        /** The participants whose pseudonym belongs to no one on the roster yet, with whether they were there before us. */
        val unmapped = LinkedHashMap<String, Boolean>()

        /** The participants a later list dropped while they were in the room: a move told in two steps lists their seat again. */
        val dropped = LinkedHashSet<String>()

        /** The member and the seat each pid's key proved, kept for a key that arrives before its sender is present. */
        val keyed = HashMap<String, Pair<String, String>>()
    }

    private val systemHooks = GroupCallHooks(hangUp = ::hangUp, held = ::setHeld)

    private val lock = Mutex()

    @Volatile
    private var live: Live? = null

    @Volatile
    private var screenVisible = false

    /** The person had confirmed the IP sheet for the call we left last. */
    private var leftConfirmed = false
    private var replaceJob: Job? = null

    /** Sends the end of the call that ended last. */
    private var endJob: Job? = null

    /** Gives the session back when the end of a call takes too long. */
    private var releaseJob: Job? = null
    private var requestJob: Job? = null

    /** Enters the room of the last seat. Under [lock]. */
    private var connectJob: Job? = null
    private var mediaJob: Job? = null
    private var watchJob: Job? = null
    private var rosterJob: Job? = null
    private var tickJob: Job? = null
    private var planJob: Job? = null
    private var sendJob: Job? = null

    /** A packet for [to]: [message] seals it outside the key lock, and a null from it, or no [message], sends a cover. */
    private class Outgoing(val keys: GroupCallKeys, val to: String, val message: (suspend () -> ByteArray?)?, val onSealed: () -> Unit = {})

    /** The cipher of the last call, which may hold sessions it has not announced. */
    @Volatile
    private var pairCipher: GroupCallPairCipher? = null

    private val screenShares = GroupScreenShares(
        scope,
        publish = media::setScreenShare,
        wanted = { manager.state.value.self.sharingScreen },
        failed = { manager.handle(GroupCallEvent.ScreenShareEnded) },
    )

    init {
        scope.launch { manager.effects.collect { attempt(it) } }
        scope.launch {
            manager.state.map { it.isEngaged }.distinctUntilChanged().collect { engaged ->
                engagement.setGroup(engaged)
                releaseJob?.cancel()
                if (engaged) {
                    startTicking()
                    surface.get().hostGroupCall()
                } else {
                    tickJob?.cancel()
                    replaceJob?.cancel()
                    releaseJob = scope.launch {
                        delay(END_HOLD_MS)
                        engagement.groupFinished()
                    }
                }
            }
        }
        scope.launch {
            manager.state.map { Triple(it.phase, it.callId, it.video) }.distinctUntilChanged().collect { (phase, callId, video) ->
                when (phase) {
                    GroupCallPhase.JOINING, GroupCallPhase.ACTIVE, GroupCallPhase.RECONNECTING -> system.get().followGroup(callId, video, systemHooks)
                    else -> system.get().endGroup()
                }
            }
        }
        scope.launch {
            system.get().audio.collect { manager.handle(GroupCallEvent.RouteChanged(it.current, it.routes)) }
        }
        scope.launch {
            // The media of a call goes from the phone's own address: at the Tor levels only a confirmed one lasts
            routeStore.torForAll.collect { tor -> if (tor && live?.confirmed == false) hangUp() }
        }
        scope.launch {
            // A call we leave with others still in it stays joinable for a while, though no peek may say so
            var last: GroupCallState? = null
            manager.state.collect { state ->
                val was = last
                last = state.takeIf { it.isEngaged }
                if (was != null && !state.isEngaged && was.participants.isNotEmpty()) was.callId?.let { sightings.leftLive(it, now()) }
            }
        }
    }

    override suspend fun callOf(callId: String): GroupCall? = calls.get(callId)

    override suspend fun groupName(groupId: String): String? = conversations.get().getConversationById(groupId)?.let { ConversationMapper.toDomainModel(it).displayName }

    override fun callsOf(groupId: String): Flow<List<GroupCall>> = calls.observeFor(groupId)

    override suspend fun peek(call: GroupCall): GroupCallPeek = gate.peek(call, patient = true)

    override suspend fun callToJoin(groupId: String, except: String?): String? {
        val open = openCalls(calls.observeFor(groupId).firstOrNull().orEmpty(), sightings.hidden.value).filter { it.callId != except }
        return firstOnOf(open, sightings::leftLiveAt, ::now, ::peekOnce)?.callId
    }

    override suspend fun peekOnce(call: GroupCall): GroupCallPeek = gate.holding(call) { withTimeoutOrNull(PEEK_BUDGET_MS) { gate.peek(call) } } ?: GroupCallPeek(null)

    override fun startPeeking(call: GroupCall) = gate.hold(call)

    override fun stopPeeking(call: GroupCall) = gate.release(call)

    override suspend fun needsWarning(groupId: String): Boolean {
        val seat = groups.get().getOurGroupDid(groupId)?.let { seats.get().ours(it) ?: it }
        return routeStore.isTor || (seat != null && mailboxes.get().mustStayOffMain(seat))
    }

    override suspend fun canCall(groupId: String): Boolean = groups.get().getOurGroupDid(groupId) != null && groups.get().getOtherMemberDids(groupId).isNotEmpty()

    override suspend fun start(groupId: String, video: Boolean, warned: Boolean): GroupCallFailure? = start(groupId, video, warned, replaces = null)

    private suspend fun start(groupId: String, video: Boolean, warned: Boolean, replaces: String?): GroupCallFailure? = lock.withLock {
        refusal(replaces)?.let { return it }
        val ourDid = groups.get().getOurGroupDid(groupId)
        if (ourDid == null || groups.get().getOtherMemberDids(groupId).isEmpty()) return GroupCallFailure.UNAVAILABLE
        val seat = seats.get().ours(ourDid) ?: return GroupCallFailure.NOT_READY
        if (needsWarning(groupId) && !warned) return GroupCallFailure.NOT_CONFIRMED
        val secret = GroupCallSecrets.newSecret()
        val start = GroupCallStart(groupId, UUID.randomUUID().toString(), secret, if (video) GroupCallMedia.VIDEO else GroupCallMedia.AUDIO)
        val before = calls.observeFor(groupId).firstOrNull().orEmpty().map { it.callId }
        val record = GroupCall(start.callId, groupId, ourDid, start.media, GroupCallStatus.LIVE, secret, now(), now(), null, ownStart = true, joinedAtMs = null)
        val next = Live(record, secret, ourDid, seat, warned)
        begin(next, GroupCallEvent.Start(start, seat, rosterOf(next), replaces), goesOn = replaces != null).also { if (it == null) watch(next, before) }
    }

    override suspend fun join(join: GroupCallJoin, warned: Boolean): GroupCallFailure? {
        // The members are to know a linked device before it takes a seat; the join goes on whatever came of it
        calls.get(join.callId)?.let { call -> guarded("Group call not announced", failed = false) { introduced(call.groupId) } }
        return join(join, warned, replaces = null)
    }

    /** @param goesOn a call that was joined moves to this one, which a lock does not stop. */
    private suspend fun join(join: GroupCallJoin, warned: Boolean, replaces: String?, goesOn: Boolean = replaces != null): GroupCallFailure? = lock.withLock {
        refusal(replaces)?.let { return it }
        val call = calls.get(join.callId)?.takeIf { it.status == GroupCallStatus.LIVE && it.secret != null } ?: return GroupCallFailure.GONE
        val ourDid = groups.get().getOurGroupDid(call.groupId) ?: return GroupCallFailure.UNAVAILABLE
        val seat = seats.get().ours(ourDid) ?: return GroupCallFailure.NOT_READY
        if (needsWarning(call.groupId) && !warned) return GroupCallFailure.NOT_CONFIRMED
        val next = Live(call, call.secret!!, ourDid, seat, warned)
        begin(next, GroupCallEvent.Join(call, seat, rosterOf(next), join.origin, join.video, replaces), goesOn)
    }

    /** What stands in the way of any group call on this device now, or null; the call [replaces], whose room is left already, does not. */
    private fun refusal(replaces: String?): GroupCallFailure? = when {
        manager.state.value.let { it.isEngaged && it.callId != replaces } || engagement.oneToOneEngaged -> GroupCallFailure.BUSY
        else -> null
    }

    private suspend fun begin(next: Live, event: GroupCallEvent, goesOn: Boolean): GroupCallFailure? {
        // The last call's Disconnect may still be on its way: its room closes before this one opens
        live?.let { disconnect(it) }
        // A pair of an earlier call that still waits to be released waits for this one as well
        pairCipher?.keepHeld()
        // Read here, where every way in passes: a lock can come while the person is asked, and a close it holds back keeps the keys open
        if (!goesOn && !session.get().checkSessionUsable()) return GroupCallFailure.UNAVAILABLE
        live = next
        // Before the seat is asked for, so nobody who stops asking about the room closes its route under the request
        next.holdsRoom = true
        gate.hold(next.call)
        if (!manager.handle(event)) {
            releaseRoom(next)
            live = null
            return GroupCallFailure.BUSY
        }
        return null
    }

    private fun releaseRoom(current: Live) {
        if (!current.holdsRoom) return
        current.holdsRoom = false
        gate.release(current.call)
    }

    override fun setMuted(muted: Boolean) {
        manager.handle(GroupCallEvent.SetMuted(muted))
    }

    override fun setCamera(on: Boolean) {
        manager.handle(GroupCallEvent.SetCamera(on))
    }

    override fun flipCamera() {
        manager.handle(GroupCallEvent.FlipCamera)
    }

    override fun setScreenShare(sourceId: String?) {
        manager.handle(GroupCallEvent.SetScreenShare(sourceId))
    }

    override fun setRoute(route: CallRoute) {
        system.get().requestRoute(route)
    }

    override fun hangUp() {
        manager.handle(GroupCallEvent.HangUp)
    }

    override fun onEndSeen(callId: String) {
        manager.handle(GroupCallEvent.EndSeen(callId))
    }

    override fun dismiss() {
        manager.handle(GroupCallEvent.Dismissed)
    }

    override fun onScreenVisible(visible: Boolean) {
        screenVisible = visible
        if (visible) surface.get().retryHost()
    }

    override fun showVideoOf(visible: Set<String>, focused: String?) = media.showVideoOf(visible, focused)

    /** The platform put the call on hold or took it off: the microphone stays shut while it is held. */
    fun setHeld(held: Boolean) {
        live?.held = held
        val muted = manager.state.value.self.muted
        media.setMicrophone(!muted && !held)
    }

    private fun startTicking() {
        tickJob?.cancel()
        tickJob = scope.launch {
            while (true) {
                delay(TICK_MS)
                manager.handle(GroupCallEvent.Tick)
            }
        }
    }

    /**
     * Has the main device announce this linked device to the members of [groupId] where one cannot know it yet; false when none of
     * them can after that. A member still owed does not hold the call back from the others, whose starts wait for their sessions.
     * A chat that still speaks from its mailbox asks nothing.
     */
    private suspend fun introduced(groupId: String): Boolean {
        val devices = introductions?.get() ?: return true
        val root = groups.get().getOurGroupDid(groupId) ?: return true
        val members = groups.get().getOtherMemberDids(groupId)
        if (members.all { devices.knownFrom(root, it) }) return true
        val seat = seats.get().ours(root) ?: return false
        return devices.ensureFrom(seat, groupId, ANNOUNCE_WAIT_MS) || members.any { devices.knownFrom(root, it) }
    }

    /** One effect that fails, as one that writes does once the lock has closed the database, is not the end of the others: the next call needs them all. */
    private suspend fun attempt(effect: GroupCallEffect) {
        val done = guarded("Group call ${effect.javaClass.simpleName} not carried out", failed = false) {
            carryOut(effect)
            true
        }
        // Nobody was told of the call, so nobody would ever come
        if (!done && effect is GroupCallEffect.AnnounceStart && liveOf(effect.start.callId) != null) hangUp()
    }

    /** What [block] returns, or [failed] after a failure that is logged by its type under [what]. A cancellation goes on. */
    private inline fun <T> guarded(what: String, failed: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "$what (${e.javaClass.simpleName})")
        failed
    }

    /** The call [callId] while it is the one we are in: an effect of the last one can still be on its way when the next begins. */
    private fun liveOf(callId: String): Live? = live?.takeIf { it.call.callId == callId }

    private suspend fun carryOut(effect: GroupCallEffect) {
        when (effect) {
            is GroupCallEffect.OpenRoom -> liveOf(effect.callId)?.let { c -> scope.launch { open(effect, c) } }
            is GroupCallEffect.AnnounceStart -> groups.get().getOurGroupDid(effect.start.groupId)?.let { ourDid ->
                calls.record(effect.start, ourDid, now(), now(), ownStart = true)
                // A start is a waking frame: it leaves now, not with whatever next flushes the outbox. One that does not
                // leave stays owed, and the next connect sends it.
                if (outbox.get().startGroupCall(effect.start)) {
                    scope.launch {
                        guarded("Group call start not sent yet", failed = Unit) {
                            // A member drops a start and a ring from a device no list of ours names to it. Asked only now, so
                            // a start that fails sends no list that would wake a contact for nothing.
                            val known = introduced(effect.start.groupId)
                            outbox.get().flush(FlushCause.Chat(effect.start.groupId))
                            // With no member told, as for a device just linked whose main one is out of reach, nobody would ever come
                            if (!known && !outbox.get().groupStartLeft(effect.start.callId)) manager.handle(GroupCallEvent.NotAnnounced(effect.start.callId))
                        }
                    }
                }
            }
            is GroupCallEffect.AnnounceEnd -> {
                outbox.get().endGroupCall(effect.groupId, effect.callId)
                calls.end(effect.callId, now())
                // Right after the start this stops the ring of every member; later the end waits for another frame to each of them
                endJob = scope.launch {
                    guarded("Group call end not sent yet", failed = Unit) { outbox.get().flush(FlushCause.Chat(effect.groupId)) }
                    // They wait a moment of their own, and need the session as the end does
                    rings.get().awaitCancels(effect.callId)
                }
            }
            is GroupCallEffect.RequestJoin -> liveOf(effect.callId)?.let { c ->
                requestJob?.cancel()
                requestJob = scope.launch { requestJoin(effect, c) }
            }
            is GroupCallEffect.ConnectMedia -> lock.withLock {
                liveOf(effect.callId)?.let { c ->
                    stopConnecting()
                    connectJob = scope.launch { connect(c) }
                }
            }
            is GroupCallEffect.Disconnect -> lock.withLock { liveOf(effect.callId)?.let { disconnect(it) } }
            is GroupCallEffect.SetMicrophone -> media.setMicrophone(enabled = effect.enabled && live?.held != true)
            is GroupCallEffect.SetCamera -> media.setCamera(effect.enabled)
            GroupCallEffect.FlipCamera -> media.flipCamera()
            is GroupCallEffect.SetScreenShare -> screenShares.request(effect.sourceId)
            is GroupCallEffect.MarkJoined -> markJoined(effect.callId)
            is GroupCallEffect.Hide -> sightings.hide(effect.callId)
            is GroupCallEffect.JoinLower -> {
                // Nobody confirmed the sheet for this other call: where it is needed, the person joins from the banner
                val refused = join(GroupCallJoin(effect.call.callId, GroupCallOrigin.STRIP), warned = false, replaces = null, goesOn = true)
                if (refused == null && effect.muted) setMuted(true)
            }
            is GroupCallEffect.StartInstead -> {
                // The person was asked about this very group a moment ago
                val warned = leftConfirmed
                replaceJob = scope.launch { replace(effect, warned) }
            }
            GroupCallEffect.Concluded -> {
                val ending = endJob
                endJob = null
                scope.launch {
                    ending?.join()
                    // Another call may have begun, which holds the session until its own end
                    if (manager.state.value.isEngaged) return@launch
                    // Only from now, and after a wait of its own, may what is owed to a pair that met in the room leave
                    pairCipher?.let { scope.launch { it.releaseHeld() } }
                    engagement.groupFinished()
                }
            }
            GroupCallEffect.Rekey -> live?.let { resend(it) }
        }
    }

    /** Another call of the group may have begun while the person waited in an empty one: it is joined, else a new one starts. */
    private suspend fun replace(left: GroupCallEffect.StartInstead, warned: Boolean) {
        val refused = guarded("Group call not replaced", failed = GroupCallFailure.UNAVAILABLE) {
            val other = callToJoin(left.groupId, except = left.callId)
            val video = manager.state.value.self.cameraOn
            if (other != null) join(GroupCallJoin(other, GroupCallOrigin.CALL_BUTTON, video), warned, left.callId) else start(left.groupId, video, warned, left.callId)
        }
        if (refused != null) manager.handle(GroupCallEvent.NotReplaced(left.callId))
    }

    private suspend fun open(effect: GroupCallEffect.OpenRoom, current: Live) {
        val room = GroupCallSecrets.room(current.secret)
        val auth = GroupCallSecrets.roomAuth(GroupCallSecrets.joinToken(current.secret))
        when (val result = gate.open(effect.ourDid, room, auth)) {
            GroupCallOpenResult.Opened -> manager.handle(GroupCallEvent.Opened(effect.token))
            is GroupCallOpenResult.Failed -> manager.handle(GroupCallEvent.OpenFailed(effect.token, result.failure))
        }
    }

    private suspend fun requestJoin(effect: GroupCallEffect.RequestJoin, current: Live) {
        val pid = GroupCallSecrets.newPid(current.secret, current.seat)
        current.pid?.let(current.leftPids::add)
        current.pid = pid
        val room = GroupCallSecrets.room(current.secret)
        val auth = Base64Url.encode(GroupCallSecrets.joinToken(current.secret))
        when (val result = gate.join(room, auth, pid, current.failedJoins)) {
            is GroupCallJoinResult.Granted -> {
                current.failedJoins = 0
                current.grant = result.grant
                manager.handle(GroupCallEvent.Granted(effect.token))
            }
            is GroupCallJoinResult.Failed -> {
                current.failedJoins++
                manager.handle(GroupCallEvent.JoinFailed(effect.token, result.failure))
            }
        }
    }

    private suspend fun connect(current: Live) {
        val grant = current.grant ?: return
        val pid = current.pid ?: return
        val pairs = cipher.get().also { pairCipher = it }
        val keys = GroupCallKeys(current.secret, current.seat, current.call.callId, pid, { current.seats }, pairs, media.frameKeys, ourRoot = current.root)
        current.keys = keys
        current.plan = GroupCallKeyPlan()
        current.present.clear()
        current.unmapped.clear()
        current.dropped.clear()
        current.own.clear()
        current.keyed.clear()
        // A new room says it all again
        current.heard.clear()
        media.frameKeys.setKey(pid, keys.ownKey)
        val sends = Channel<Outgoing>(Channel.UNLIMITED)
        current.sends = sends
        sendJob?.cancel()
        sendJob = scope.launch { for (outgoing in sends) send(outgoing) }
        mediaJob?.cancel()
        // Collecting starts before the room does, so no event of its connect is missed
        val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
        mediaJob = scope.launch {
            val events = media.events
            ready.complete(Unit)
            events.collect { event -> current.keysLock.withLock { onMedia(event, current, keys) } }
        }
        ready.await()
        planJob?.cancel()
        planJob = scope.launch { runPlan(current, keys) }
        watchRoster(current, keys)
        if (live !== current) return
        media.connect(grant, pid, current.call.callId.toByteArray(Charsets.UTF_8)) { current.confirmed && live === current && manager.state.value.isEngaged }
    }

    private suspend fun rosterOf(current: Live): Map<String, RosterEntry> {
        val members = groups.get().getGroupMembers(current.call.groupId).firstOrRefusal()
        current.roster = members.filter { it.groupDid != current.root }.associate { it.groupDid to it.entry() }
        current.siblings = seats.get().siblings(current.root, current.seat)
        current.seats = seatsOf(current, current.roster.keys, current.siblings)
        return current.roster
    }

    /** The members' seats, none of our own among them, whoever's list names one. */
    private suspend fun seatsOf(current: Live, roots: Set<String>, siblings: Set<String>): Map<String, String> = seats.get().of(roots.toList()) - siblings - current.seat

    private fun GroupMember.entry() = RosterEntry(shownName, picture, chatId, firstDid)

    private suspend fun onMedia(event: GroupCallMediaEvent, current: Live, keys: GroupCallKeys) {
        val about = when (event) {
            is GroupCallMediaEvent.RemotePresent -> event.pid
            is GroupCallMediaEvent.RemoteLeft -> event.pid
            is GroupCallMediaEvent.Data -> event.pid
            is GroupCallMediaEvent.FrameFailure -> event.pid
            else -> null
        }
        if (about != null && about in current.leftPids) return
        when (event) {
            GroupCallMediaEvent.Connected -> manager.handle(GroupCallEvent.MediaConnected)
            GroupCallMediaEvent.Reconnecting -> manager.handle(GroupCallEvent.MediaReconnecting)
            GroupCallMediaEvent.Reconnected -> manager.handle(GroupCallEvent.MediaReconnected)
            is GroupCallMediaEvent.Dropped -> if (manager.handle(GroupCallEvent.MediaDropped(event.failure))) {
                DiagLog.event(DiagCode.CALL_SETUP, DiagKey.OUTCOME to DiagGroupJoin.MEDIA, DiagKey.ICE to 0)
            }
            is GroupCallMediaEvent.RemotePresent -> appeared(current, keys, event.pid, event.existing)
            is GroupCallMediaEvent.RemoteLeft -> {
                current.heard.remove(event.pid)
                departed(current, keys, event.pid)
            }
            is GroupCallMediaEvent.Data -> when (val result = keys.receive(event.pid, event.payload)) {
                is GroupCallKeys.Result.Proven -> {
                    proved(current, event.pid, result.memberDid, result.seatDid)
                    step(current, keys, GroupCallKeyPlan.Event.KeyReceived(event.pid, result.memberDid, monotonic.elapsedRealtimeMs()))
                }
                is GroupCallKeys.Result.Needed -> {
                    proved(current, event.pid, result.memberDid, result.seatDid)
                    step(current, keys, GroupCallKeyPlan.Event.NeedReceived(event.pid, result.memberDid, monotonic.elapsedRealtimeMs()))
                }
                GroupCallKeys.Result.Dropped -> Unit
            }
            is GroupCallMediaEvent.Speakers -> manager.handle(GroupCallEvent.Speakers(event.pids))
            is GroupCallMediaEvent.RemoteState -> {
                current.heard.getOrPut(event.pid, ::Heard).let {
                    it.muted = event.muted ?: it.muted
                    it.camera = event.camera ?: it.camera
                }
                manager.handle(GroupCallEvent.RemoteState(event.pid, event.muted, event.camera))
            }
            is GroupCallMediaEvent.RemoteScreen -> {
                current.heard.getOrPut(event.pid, ::Heard).sharing = event.sharing
                manager.handle(GroupCallEvent.RemoteScreen(event.pid, event.sharing))
            }
            GroupCallMediaEvent.ScreenShareEnded -> manager.handle(GroupCallEvent.ScreenShareEnded)
            is GroupCallMediaEvent.FrameFailure -> if (event.failing) step(current, keys, GroupCallKeyPlan.Event.KeyMissing(event.pid, monotonic.elapsedRealtimeMs()))
        }
    }

    private fun appeared(current: Live, keys: GroupCallKeys, pid: String, existing: Boolean) {
        keys.arrived(pid)
        current.dropped.remove(pid)
        if (ownSeat(current, pid) != null) {
            appearedOwn(current, keys, pid)
            return
        }
        val member = keys.memberOf(pid)
        if (member == null) {
            current.unmapped[pid] = existing
            manager.handle(GroupCallEvent.StrangerJoined(pid))
        } else {
            seen(current, pid)
        }
        val now = monotonic.elapsedRealtimeMs()
        step(current, keys, if (existing) GroupCallKeyPlan.Event.PeerPresent(pid, member, now) else GroupCallKeyPlan.Event.PeerJoined(pid, member, now))
    }

    /** The DID of our own account [pid] was made for, ours included; null for anybody else's. */
    private fun ownSeat(current: Live, pid: String): String? = GroupCallSecrets.memberOf(current.secret, pid, current.siblings + current.seat)

    /** A seat of our own gets cover only. One under our own DID is what is left of us, and nobody: any other is a device of ours in the call. */
    private fun appearedOwn(current: Live, keys: GroupCallKeys, pid: String) {
        current.own.add(pid)
        if (ownSeat(current, pid) != current.seat) manager.handle(GroupCallEvent.OwnJoined(pid))
        step(current, keys, GroupCallKeyPlan.Event.Own(pid, monotonic.elapsedRealtimeMs()))
    }

    private fun seen(current: Live, pid: String) {
        current.present.add(pid)
        manager.handle(GroupCallEvent.RemoteJoined(pid))
        current.heard[pid]?.let {
            manager.handle(GroupCallEvent.RemoteState(pid, it.muted, it.camera))
            if (it.sharing) manager.handle(GroupCallEvent.RemoteScreen(pid, sharing = true))
        }
        current.keyed[pid]?.let { (member, seat) -> manager.handle(GroupCallEvent.Proven(pid, member, seat)) }
    }

    private fun proved(current: Live, pid: String, memberDid: String, seatDid: String) {
        current.keyed[pid] = memberDid to seatDid
        manager.handle(GroupCallEvent.Proven(pid, memberDid, seatDid))
    }

    private fun departed(current: Live, keys: GroupCallKeys, pid: String) {
        keys.departed(pid)
        current.present.remove(pid)
        current.unmapped.remove(pid)
        current.dropped.remove(pid)
        current.own.remove(pid)
        current.keyed.remove(pid)
        manager.handle(GroupCallEvent.RemoteLeft(pid))
        step(current, keys, GroupCallKeyPlan.Event.PeerLeft(pid, monotonic.elapsedRealtimeMs()))
    }

    /** The room came back with the same pseudonym: who is in it is looked at again, our key goes to everyone proven and a `need` to all. */
    private suspend fun resend(current: Live) {
        val keys = current.keys ?: return
        current.keysLock.withLock {
            val room = media.participants() - current.leftPids
            current.dropped.retainAll(room)
            (current.present + current.unmapped.keys + current.own).filter { it !in room }.forEach {
                current.heard.remove(it)
                departed(current, keys, it)
            }
            room.filter { it !in current.present && it !in current.unmapped && it !in current.own }.forEach { appeared(current, keys, it, existing = false) }
            step(current, keys, GroupCallKeyPlan.Event.Resend(monotonic.elapsedRealtimeMs()))
        }
    }

    /**
     * Carries out what the plan says to [event], under [Live.keysLock]: keys move here, and the packets that hand them out are only
     * queued with the key they carry, to be sealed and sent after the lock is released ([send]), in the order they were decided.
     */
    private fun step(current: Live, keys: GroupCallKeys, event: GroupCallKeyPlan.Event) {
        for (effect in current.plan.handle(event)) {
            when (effect) {
                is GroupCallKeyPlan.Effect.SendOwn -> deliver(current, keys, effect.to, effect.covers, keys.pending ?: keys.ownKey)
                is GroupCallKeyPlan.Effect.RatchetAndSend -> {
                    keys.ratchet()
                    deliver(current, keys, effect.to, effect.covers, keys.pending ?: keys.ownKey)
                }
                is GroupCallKeyPlan.Effect.Rotate -> deliver(current, keys, effect.to, effect.covers, keys.rotate())
                GroupCallKeyPlan.Effect.Activate -> {
                    keys.apply()
                    current.pid?.let { media.frameKeys.setKey(it, keys.ownKey) }
                }
                is GroupCallKeyPlan.Effect.DropKey -> media.frameKeys.dropKey(effect.pid)
                is GroupCallKeyPlan.Effect.SendNeed -> current.sends?.trySend(Outgoing(keys, effect.to, { keys.needOf(effect.to) }) { asked(current, keys, effect.to) })
                is GroupCallKeyPlan.Effect.SendCover -> current.sends?.trySend(Outgoing(keys, effect.to, null))
            }
        }
        current.planWake.trySend(Unit)
    }

    /** One packet to each of [to] and [covers]: [key] where it can be sealed, else a cover of the same size. */
    private fun deliver(current: Live, keys: GroupCallKeys, to: List<String>, covers: List<String>, key: ByteArray) {
        val sends = current.sends ?: return
        to.forEach { pid -> sends.trySend(Outgoing(keys, pid, { keys.sealed(pid, key) })) }
        covers.forEach { sends.trySend(Outgoing(keys, it, null)) }
    }

    private suspend fun send(outgoing: Outgoing) {
        val packet = guarded("Group call key not sealed", failed = null) { outgoing.message?.invoke() }
        media.sendData(outgoing.to, packet ?: outgoing.keys.cover(outgoing.to))
        if (packet != null) outgoing.onSealed()
    }

    /** An app from before device seats drops what a linked device sends, so an ask of ours that stays unanswered is what shows it. */
    private fun asked(current: Live, keys: GroupCallKeys, pid: String) {
        if (current.seat == current.root) return
        keys.mainDeviceOf(pid)?.let { manager.handle(GroupCallEvent.Asked(pid, it)) }
    }

    /** The plan's timer: it ticks when something is due, and sleeps until then or until an event changes what is due. */
    private suspend fun runPlan(current: Live, keys: GroupCallKeys) {
        while (true) {
            val wait = current.keysLock.withLock {
                val now = monotonic.elapsedRealtimeMs()
                val due = current.plan.nextDue
                if (due != null && due <= now) {
                    step(current, keys, GroupCallKeyPlan.Event.Tick(now))
                    current.plan.nextDue?.let { (it - now).coerceAtLeast(MIN_PLAN_WAIT_MS) }
                } else {
                    due?.let { it - now }
                }
            }
            if (wait == null) current.planWake.receive() else withTimeoutOrNull(wait) { current.planWake.receive() }
        }
    }

    /**
     * Group membership and devices during the call. A member who was removed or left, a device that left its member's list and every
     * seat of a member whose identity key changed are dropped, so their pseudonyms map to nobody and are refused, and the key is
     * rotated for those who stay. A member or a device added meanwhile maps the pseudonyms that were looked at before it was known.
     * If we are no longer in the group the call ends here.
     */
    private fun watchRoster(current: Live, keys: GroupCallKeys) {
        rosterJob?.cancel()
        rosterJob = scope.launch {
            var pinned = emptyMap<String, String>()
            combine(groups.get().getGroupMembers(current.call.groupId), seats.get().changes(current.seat), ::Pair).collect { (members, identities) ->
                // Our group DID may have moved to a new root meanwhile: the call goes on where this device's seat is still the same
                val root = groups.get().getOurGroupDid(current.call.groupId)?.takeIf { it == current.root || seats.get().standing(it) == current.seat }
                if (root == null || members.none { it.groupDid == root }) {
                    // A set read before our root moved again lacks the new DID, which the next one has: we are gone when the stored set lacks it too
                    val older = root != null && root != current.root && groups.get().getGroupMembers(current.call.groupId).firstOrNull()?.any { it.groupDid == root } != false
                    if (!older) manager.handle(GroupCallEvent.Removed)
                    return@collect
                }
                current.keysLock.withLock {
                    current.root = root
                    keys.ourRoot = root
                    val next = members.filter { it.groupDid != current.root }.associate { it.groupDid to it.entry() }
                    val siblings = seats.get().siblings(current.root, current.seat)
                    val nextSeats = seatsOf(current, next.keys, siblings)
                    val renewed = pinned.filter { (did, key) -> identities[did]?.let { it != key } == true }.keys
                    // What a pair forgot is not taken as a new key when it comes back
                    pinned = pinned + identities
                    val rekeyed = current.seats.filter { (seat, root) -> seat in renewed || root in renewed }.keys
                    val pids = keys.pidsOf((current.seats.keys - nextSeats.keys) + rekeyed, current.present)
                    // Looked at again at once: the member's new phone may be the one in the room, and what the old one holds opens nothing
                    val back = keys.pidsOf(rekeyed intersect nextSeats.keys, current.present)
                    current.roster = next
                    current.seats = nextSeats
                    current.siblings = siblings
                    manager.handle(GroupCallEvent.Roster(next))
                    pids.forEach { departed(current, keys, it) }
                    // Dropped by an earlier set and listed by this one: it joins anew and proves itself before it is keyed or heard
                    current.dropped.filter { keys.memberOf(it) != null || ownSeat(current, it) != null }.forEach { appeared(current, keys, it, existing = false) }
                    current.dropped.addAll(pids)
                    back.forEach { appeared(current, keys, it, existing = false) }
                    current.own.filter { ownSeat(current, it) == null }.forEach {
                        departed(current, keys, it)
                        current.dropped.add(it)
                    }
                    current.unmapped.keys.toList().forEach { pid ->
                        if (ownSeat(current, pid) != null) {
                            current.unmapped.remove(pid)
                            appearedOwn(current, keys, pid)
                            return@forEach
                        }
                        val member = keys.memberOf(pid) ?: return@forEach
                        current.unmapped.remove(pid)
                        seen(current, pid)
                        step(current, keys, GroupCallKeyPlan.Event.Mapped(pid, member, monotonic.elapsedRealtimeMs()))
                    }
                }
            }
        }
    }

    /**
     * While our start is young, a start of the same group with a lower call id that arrives is the call simultaneous starts agree on, if
     * someone is in it. Of several the lowest one that is on is followed, so each is given up only once those below it have answered. A
     * call whose id was among those [before] our start is not one: a tap would have joined it.
     */
    private fun watch(current: Live, before: List<String>) {
        watchJob?.cancel()
        watchJob = scope.launch {
            val startedAt = monotonic.elapsedRealtimeMs()
            val known = before.toHashSet()
            val asked = ConcurrentSkipListMap<String, Deferred<Boolean>>()
            calls.observeFor(current.call.groupId).collect { all ->
                val seenAt = monotonic.elapsedRealtimeMs()
                if (seenAt - startedAt >= GroupCallManager.OWN_START_MOVE_MS) return@collect
                all.filter { it.status == GroupCallStatus.LIVE && it.callId < current.call.callId && known.add(it.callId) }.sortedBy { it.callId }.forEach { lower ->
                    val on = async { isOn(lower) }
                    asked[lower.callId] = on
                    launch {
                        if (on.await() && asked.headMap(lower.callId).values.toList().awaitAll().none { it } && isLive(lower)) manager.handle(GroupCallEvent.LowerCallSeen(lower, seenAt))
                    }
                }
            }
        }
    }

    /**
     * Whether someone is in the room of [lower]. An empty room or no answer is asked again [LOWER_AGAIN_MS] later: its starter may be between
     * two seats. A room that answers nothing both times counts as on, one the mediator does not hold never does.
     */
    private suspend fun isOn(lower: GroupCall): Boolean {
        val first = peekOnce(lower)
        if (first.notFound) return false
        if ((first.count ?: 0) > 0) return isLive(lower)
        delay(LOWER_AGAIN_MS)
        val again = peekOnce(lower)
        return !again.notFound && (again.count ?: first.count) != 0 && isLive(lower)
    }

    private suspend fun isLive(call: GroupCall): Boolean = calls.get(call.callId)?.status == GroupCallStatus.LIVE

    /**
     * Gives up the connect that is still on its way, so that it can neither enter its room after we left nor speak for the next one. A
     * native call does not stop when it is told to: the media layer lets go of what such a connect makes later.
     */
    private suspend fun stopConnecting() {
        val connecting = connectJob ?: return
        connectJob = null
        connecting.cancel()
        withTimeoutOrNull(CONNECT_STOP_MS) { connecting.join() }
    }

    /** Closes the room of [current] and forgets the call, under [lock]. */
    private suspend fun disconnect(current: Live) {
        leftConfirmed = current.confirmed
        screenShares.reset()
        requestJob?.cancel()
        stopConnecting()
        mediaJob?.cancel()
        planJob?.cancel()
        sendJob?.cancel()
        watchJob?.cancel()
        rosterJob?.cancel()
        requestJob = null
        mediaJob = null
        planJob = null
        sendJob = null
        watchJob = null
        rosterJob = null
        guarded("Group call room not closed", failed = Unit) { media.disconnect() }
        releaseRoom(current)
        current.keys = null
        current.sends = null
        live = null
    }

    /** The first time this device is in a call another device or member started, its other devices stop ringing for it. */
    private suspend fun markJoined(callId: String) {
        val before = calls.get(callId)
        calls.markJoined(callId, now())
        if (before == null || before.ownStart || before.joinedAtMs != null) return
        // Beside the effects of the call, which do not wait for a frame to our own devices
        scope.launch { handled.get().group(before.groupId, callId, CallHandledHow.JOINED, now() - before.startedAtMs) }
    }

    private fun now(): Long = System.currentTimeMillis()

    private companion object {
        /** How long the room of a lower call nobody was found in is given before it is asked again. */
        const val LOWER_AGAIN_MS = 4_000L

        const val TAG = "GroupCallRuntime"
        const val ANNOUNCE_WAIT_MS = 3_000L
        const val TICK_MS = 1_000L

        /** How long after its end a call may hold the session of a locked app. */
        const val END_HOLD_MS = 5_000L
        const val MIN_PLAN_WAIT_MS = 10L

        /** Long enough for the call library to load on a slow phone. */
        const val CONNECT_STOP_MS = 3_000L
    }
}
