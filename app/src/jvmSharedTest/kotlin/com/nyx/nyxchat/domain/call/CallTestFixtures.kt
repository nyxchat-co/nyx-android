package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.IceCandidate
import com.nyx.nyxchat.domain.call.model.IceServer
import com.nyx.nyxchat.domain.call.model.IceServersGrant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent

/** Fixed ids: [LOW_ID] wins a glare against every other id here. */
internal object CallIds {
    val LOW_ID: CallId = id("10000000-0000-4000-8000-000000000001")
    val MID_ID: CallId = id("50000000-0000-4000-8000-000000000002")
    val HIGH_ID: CallId = id("f0000000-0000-4000-8000-000000000003")
    val OTHER_ID: CallId = id("a0000000-0000-4000-9000-000000000004")
    val FOURTH_ID: CallId = id("b0000000-0000-4000-a000-000000000005")

    fun id(value: String): CallId = requireNotNull(CallId.parse(value)) { "not a v4 UUID: $value" }
}

internal val BOB = CallPeer(conversationId = "conv-bob", ourDid = "did:peer:2.us-with-bob", peerDid = "did:peer:2.bob")
internal val CAROL = CallPeer(conversationId = "conv-carol", ourDid = "did:peer:2.us-with-carol", peerDid = "did:peer:2.carol")
internal val DAVE = CallPeer(conversationId = "conv-dave", ourDid = "did:peer:2.us-with-dave", peerDid = "did:peer:2.dave")

internal fun grant(username: String = "turn-user-1", ttlSeconds: Long = 600): IceServersGrant = IceServersGrant(
    servers = listOf(IceServer(listOf("turn:turn.example.net:3478?transport=udp", "turns:turn.example.net:443?transport=tcp"), username, "credential")),
    ttlSeconds = ttlSeconds,
)

/** A session description whose ICE username fragment is [ufrag]. */
internal fun sdp(ufrag: String): String = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\na=group:BUNDLE 0 1\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=ice-ufrag:$ufrag\r\na=ice-pwd:password\r\na=mid:0\r\n"

internal fun candidate(index: Int): IceCandidate = IceCandidate("candidate:$index 1 udp 41885439 104.30.0.$index 6123$index typ relay raddr 0.0.0.0 rport 0 generation 0", "0", 0)

internal fun offer(callId: CallId, media: CallMedia = CallMedia.AUDIO, ufrag: String = "peer", seq: Long = 1): CallSignal.Offer = CallSignal.Offer(callId, seq, media, sdp(ufrag))

/** The fakes behind [CallEnvironment]: unlocked, in the foreground, with keys open, until a test says otherwise. */
internal class FakeCallEnvironment : CallEnvironment {
    var keysOpen = true
    var sessionUsable = true
    var keyguardLocked = false
    var inForeground = true
    var usesTor = false
    var microphoneGranted = true
    var otherCallEngaged = false

    /** No keys at all: the app lock closed the session. */
    fun closeKeys() {
        keysOpen = false
        sessionUsable = false
    }

    /** A PIN opened the session again. */
    fun openKeys() {
        keysOpen = true
        sessionUsable = true
    }

    override fun keysOpen(): Boolean = keysOpen
    override fun sessionUsable(): Boolean = sessionUsable
    override fun keyguardLocked(): Boolean = keyguardLocked
    override fun inForeground(): Boolean = inForeground
    override fun usesTor(): Boolean = usesTor
    override fun microphoneGranted(): Boolean = microphoneGranted
    override fun otherCallEngaged(): Boolean = otherCallEngaged
}

/** `call_seen` in memory; survives a new [CallManager] the way the Room table survives a process. */
internal class FakeCallSeenStore : CallSeenStore {
    val marks = HashMap<CallId, CallSeenMark>()
    var failLookups = false

    override suspend fun lookup(callId: CallId): CallSeenMark? {
        check(!failLookups) { "database failed" }
        return marks[callId]
    }

    override suspend fun record(callId: CallId, ended: Boolean) {
        if (ended) marks[callId] = CallSeenMark.ENDED else marks.putIfAbsent(callId, CallSeenMark.SEEN)
    }
}

/**
 * One device: a [CallManager] on the test scheduler's virtual time, with its effects collected
 * as they are produced. [effects] holds everything since the last [take].
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CallHarness(
    private val testScope: TestScope,
    val environment: FakeCallEnvironment = FakeCallEnvironment(),
    val seen: FakeCallSeenStore = FakeCallSeenStore(),
    ids: List<CallId> = listOf(CallIds.MID_ID),
) {
    private val idQueue = ArrayDeque(ids)
    val manager = CallManager(
        clock = { testScope.testScheduler.currentTime },
        environment = environment,
        callSeen = seen,
        scope = testScope.backgroundScope,
        newCallId = { idQueue.removeFirst() },
    )
    val effects = mutableListOf<CallEffect>()

    init {
        testScope.backgroundScope.launch(UnconfinedTestDispatcher(testScope.testScheduler)) {
            manager.effects.collect { effects += it }
        }
    }

    val state: CallState get() = manager.state.value
    val now: Long get() = testScope.testScheduler.currentTime

    suspend fun handle(event: CallEvent): Boolean = manager.handle(event)

    /** The effects so far, which are then forgotten. */
    fun take(): List<CallEffect> = effects.toList().also { effects.clear() }

    inline fun <reified T : CallEffect> taken(): List<T> = take().filterIsInstance<T>()

    /** Lets [ms] of virtual time pass and runs every timer that came due. */
    fun advance(ms: Long) {
        testScope.advanceTimeBy(ms)
        testScope.runCurrent()
    }

    fun sent(): List<CallSignal> = effects.filterIsInstance<CallEffect.SendSignal>().map { it.signal }

    suspend fun receive(signal: CallSignal, from: CallPeer = BOB, ageMs: Long = 0, ringId: Long? = null): Boolean = handle(CallEvent.SignalReceived(from, signal, ageMs, ringId))

    /** The token of the last `ice-servers-request`. */
    fun lastGrantToken(): Long = effects.filterIsInstance<CallEffect.RequestIceServers>().last().token

    fun lastOp(): Long = when (val effect = effects.last { it is CallEffect.CreateOffer || it is CallEffect.CreateAnswer || it is CallEffect.CreateRenegotiation || it is CallEffect.AnswerRenegotiation }) {
        is CallEffect.CreateOffer -> effect.op
        is CallEffect.CreateAnswer -> effect.op
        is CallEffect.CreateRenegotiation -> effect.op
        is CallEffect.AnswerRenegotiation -> effect.op
        else -> error("no description operation")
    }

    /** Our call to [peer], through the grant and the offer, to `OFFERED`. Returns the offer that went out. */
    suspend fun callUntilOffered(peer: CallPeer = BOB, media: CallMedia = CallMedia.AUDIO, ufrag: String = "ours"): CallSignal.Offer {
        check(handle(CallEvent.StartCall(peer, media, warned = peer.mailbox)))
        // A call on a mailbox proves the pack before the TURN request
        if (peer.mailbox) check(handle(CallEvent.PackChecked(effects.filterIsInstance<CallEffect.CheckPack>().last().token, packed = true)))
        check(handle(CallEvent.IceServersGranted(lastGrantToken(), grant())))
        val callId = requireNotNull(state.call).callId
        check(handle(CallEvent.LocalDescriptionReady(callId, lastOp(), sdp(ufrag))))
        return sent().filterIsInstance<CallSignal.Offer>().last()
    }

    /** Our call, answered by [peer] and connected, to `ACTIVE`. */
    suspend fun callUntilActive(peer: CallPeer = BOB, media: CallMedia = CallMedia.AUDIO, remoteMedia: CallMedia = media): CallId {
        val ours = callUntilOffered(peer, media)
        check(receive(CallSignal.Answer(ours.callId, 1, 1, remoteMedia, sdp("theirs")), peer))
        check(handle(CallEvent.IceConnected(ours.callId)))
        return ours.callId
    }

    /** [peer]'s call to us, accepted with [media] and connected, to `ACTIVE`. */
    suspend fun answerUntilActive(callId: CallId, peer: CallPeer = BOB, offered: CallMedia = CallMedia.AUDIO, media: CallMedia = offered, warned: Boolean = false): CallId {
        check(receive(offer(callId, offered), peer))
        check(handle(CallEvent.Accept(media, warned)))
        check(handle(CallEvent.IceServersGranted(lastGrantToken(), grant())))
        check(handle(CallEvent.LocalDescriptionReady(callId, lastOp(), sdp("ours"))))
        val answer = sent().filterIsInstance<CallSignal.Answer>().last()
        check(handle(CallEvent.RelayAcked(callId, answer.seq)))
        check(handle(CallEvent.IceConnected(callId)))
        return callId
    }
}

/**
 * Two devices calling each other through a simulated relay and media engine. Each device answers
 * its own grant requests and description operations at once; signals wait on the wire until
 * [pump] delivers them, so a test can let two offers cross.
 */
internal class CallPair(testScope: TestScope, aIds: List<CallId>, bIds: List<CallId>) {
    val a = CallHarness(testScope, ids = aIds)
    val b = CallHarness(testScope, ids = bIds)

    /** Each device's view of the other. */
    val aSeesB = CallPeer("conv-a-b", ourDid = "did:peer:2.a", peerDid = "did:peer:2.b")
    val bSeesA = CallPeer("conv-b-a", ourDid = "did:peer:2.b", peerDid = "did:peer:2.a")

    /** Everything each device produced, for assertions; [CallHarness.effects] is consumed by [pump]. */
    val aLog = mutableListOf<CallEffect>()
    val bLog = mutableListOf<CallEffect>()

    private val toA = ArrayDeque<CallSignal>()
    private val toB = ArrayDeque<CallSignal>()
    private var ufrags = 0

    /** Runs both engines and relays until nothing moves; with [deliver] false, signals stay on the wire. */
    suspend fun pump(deliver: Boolean = true) {
        var moved = true
        while (moved) {
            moved = step(a, aLog, toB) or step(b, bLog, toA)
            if (deliver) {
                while (toB.isNotEmpty()) {
                    b.handle(CallEvent.SignalReceived(bSeesA, toB.removeFirst(), 0))
                    moved = true
                }
                while (toA.isNotEmpty()) {
                    a.handle(CallEvent.SignalReceived(aSeesB, toA.removeFirst(), 0))
                    moved = true
                }
            }
        }
    }

    fun sentBy(log: List<CallEffect>): List<CallSignal> = log.filterIsInstance<CallEffect.SendSignal>().map { it.signal }

    private suspend fun step(device: CallHarness, log: MutableList<CallEffect>, wire: ArrayDeque<CallSignal>): Boolean {
        val effects = device.take()
        log += effects
        for (effect in effects) {
            when (effect) {
                is CallEffect.RequestIceServers -> device.handle(CallEvent.IceServersGranted(effect.token, grant()))
                is CallEffect.CreateOffer -> device.handle(CallEvent.LocalDescriptionReady(effect.callId, effect.op, sdp(nextUfrag())))
                is CallEffect.CreateAnswer -> device.handle(CallEvent.LocalDescriptionReady(effect.callId, effect.op, sdp(nextUfrag())))
                is CallEffect.CreateRenegotiation -> device.handle(CallEvent.LocalDescriptionReady(effect.callId, effect.op, sdp(nextUfrag())))
                is CallEffect.AnswerRenegotiation -> device.handle(CallEvent.LocalDescriptionReady(effect.callId, effect.op, sdp(nextUfrag())))
                is CallEffect.SendSignal -> {
                    wire.addLast(effect.signal)
                    device.handle(CallEvent.RelayAcked(effect.signal.callId, effect.signal.seq))
                }
                else -> Unit
            }
        }
        return effects.isNotEmpty()
    }

    private fun nextUfrag(): String = "uf%04d".format(++ufrags)
}
