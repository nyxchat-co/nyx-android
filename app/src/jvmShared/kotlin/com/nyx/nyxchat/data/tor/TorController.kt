package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.diag.torReason
import com.nyx.nyxchat.data.diag.torTransport
import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.tor.LevelNotChosenException
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.io.File
import java.net.PasswordAuthentication
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one owner of the Tor client for anonymous whistles and for the main account
 * while all chats go through Tor.
 *
 * Nothing runs until a caller asks. The four cases that may ask are a whistle that is not closed
 * with the app in the foreground, the Whistles directory or the new-whistle flow, Advanced > Tor,
 * and the main account's socket and transfers while "Use Tor for all chats" is on; the callers are
 * the whistle link, the main socket's dialer and the screens, not this class. Each asks with its
 * own [TorHold], which only the Tor screen's ends before the session does. Building the controller
 * loads no native code and creates no file.
 *
 * Lifecycle, one at a time ([start], [stop], [wipe] share a lock):
 *  - [start] takes the person's [TorBridgeChoice], picks the route, runs the pluggable transport
 *    it needs, starts navia-tor with the baked onion hosts and returns while the client
 *    bootstraps; [status] follows it. A [start] with the choice the session already has never
 *    touches the route.
 *  - The route is the controller's. A supervisor per session reads the status, a clock that runs
 *    only while the phone is online and the client awake, and the default-network events; it makes
 *    no request of its own. When a route is judged blocked ([TorRouteWatch]) the session moves down
 *    the ladder of [TorRoutePolicy] (direct, then a bridge: webtunnel lines when there are any,
 *    else Snowflake), and a network change starts again from the top. Every move keeps the holds,
 *    bumps the generation and does not publish [TorStatus.Off]. There is no
 *    clearnet fallback.
 *    [route] says where the session is.
 *  - [setDormant] puts a running client to sleep in the background and wakes it on resume, except
 *    while [TorHold.MAIN] is held: the main socket and its transfers go on in the background, so
 *    the client stays awake for them, and sleeps as asked once the hold ends.
 *  - [hold] and [release] say who still wants a client that runs: a caller [hold]s before it
 *    [start]s, and [release] of the last hold stops the client, so a start made only for a screen
 *    does not outlive it. [stop] and [wipe] drop every hold.
 *  - [stop] ends the session and keeps the state on disk, so the next start is warm.
 *  - [wipe] ends the session and deletes the state and cache directories (the last whistle is
 *    deleted, the user resets Tor, the device is wiped). It also works in a process that never
 *    started Tor.
 *
 * Ports for [TorHttp] come from [openPort]: one isolated loopback SOCKS5 port per key, which
 * allows only the baked onion hosts on port 80 (navia-tor's rule), so neither this code nor any
 * other app on the phone can leave for the clearnet through it. A caller's key is any text, a
 * whistle DID included; the native client gets [nativeIsolationKey] of it (its keys are at most
 * 256 bytes, and a DID never crosses into native code or its logs). A port stays open until
 * [closePort] of the same key, and the client allows 64 at once, so the owner of a key closes it.
 * Every port wants a login (RFC 1929): the username is the key the native client sees, the
 * password is its session secret. [socksLogin] reads the secret at the moment of a connection;
 * the controller never keeps it, so it ends with the session and is another one after a restart.
 *
 * Failure and cancellation: a [start] that fails or is cancelled leaves nothing running (no
 * transport, no listener, status [TorStatus.Failed] or [TorStatus.Off]); [stop] and [wipe] finish
 * once begun, whatever cancels their caller.
 */
@Singleton
class TorController internal constructor(
    private val engine: TorEngine,
    private val transports: BridgeTransports,
    private val directories: TorDirectories,
    private val onionHosts: OnionHosts,
    private val policy: TorRoutePolicy,
    private val network: TorNetwork,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Whether the person picked a privacy level: until then Tor starts for nobody. */
    private val levelChosen: () -> Boolean = { true },
) : TorPorts {

    @Inject
    constructor(
        engine: UniffiTorEngine,
        transports: BridgeTransports,
        onionHosts: OnionHosts,
        policy: TorRoutePolicy,
        network: TorNetwork,
        @ApplicationScope scope: CoroutineScope,
        dirs: AppDirs,
        routeStore: MediatorRouteStore,
    ) : this(
        engine,
        transports,
        TorDirectories.under(dirs.noBackupFiles),
        onionHosts,
        policy,
        network,
        scope,
        levelChosen = { routeStore.isLevelChosen },
    )

    private val lifecycle = Mutex()

    /** Who wants the client to run: a [release] stops it only when this is empty. */
    private val holds = ConcurrentHashMap.newKeySet<TorHold>()
    private val _status = MutableStateFlow<TorStatus>(TorStatus.Off)
    private val _route = MutableStateFlow(TorRoute.NONE)

    // The route clock rests while the client sleeps or the phone is offline, so nothing wakes every second for nothing
    private val resting = MutableStateFlow(false)

    // What a round that did not launch learned: the next start goes on with it
    private var carried: Carry? = null

    /** Where the client is. [TorStatus.Off] until the first [start]. */
    val status: StateFlow<TorStatus> = _status.asStateFlow()

    /** The route the session runs on, and whether the phone is offline. */
    val route: StateFlow<TorRoute> = _route.asStateFlow()

    /** The session that is running, or null. Written under [lifecycle]; read by [openPort] and [isCurrent]. */
    @Volatile
    private var session: Session? = null

    // Which session's status events count. 0 while nothing runs, so a late event of an ended one is dropped.
    @Volatile
    private var listening = 0L
    private var nextGeneration = 0L

    @Volatile
    private var dormant = false

    // Direct is tried again once per process, at the first session that is more than a wake pass or an answered ring
    private var coldStartDone = false

    // When direct was last judged blocked, in memory only: it keeps a flapping network from a direct attempt at every switch
    private var lastDirectVerdictAt: Long? = null

    /**
     * Starts the client for the choice [choice] reads, or does nothing at all to a client that runs:
     * its route and its choice are changed only by [reroute]. [choice] is read under the lifecycle
     * lock, at the launch, so bridge lines saved a moment before a start are never missed: a
     * [reroute] that found nothing running changed nothing but the saved lines, and the start that
     * follows reads them.
     * Returns the status as it stands: the bootstrap goes on in the background, so [TorStatus.Ready]
     * comes through [status]. The caller's [hold] is taken under the lifecycle lock, so a [stop] or
     * [wipe] cannot fall between the hold and the start.
     *
     * A wake pass runs with the key store closed and a wake log with entries proves a choice was made,
     * so it starts without asking; any other caller waits for the person's first choice.
     *
     * @throws LevelNotChosenException when no privacy level is chosen
     */
    suspend fun start(choice: () -> TorBridgeChoice, hold: TorHold? = null): TorStatus = lifecycle.withLock {
        if (hold != TorHold.WAKE && !levelChosen()) throw LevelNotChosenException()
        if (hold != null) hold(hold)
        if (session != null) return@withLock _status.value
        if (onionHosts.isEmpty) return@withLock fail(CODE_NO_ONION_HOSTS)
        val trigger = when {
            holds.isNotEmpty() && holds.all { it == TorHold.WAKE } -> RouteTrigger.WAKE_ONLY
            // A caller waits for this one: the route that worked last goes first, and direct has its try at the next session
            TorHold.RING in holds || coldStartDone -> RouteTrigger.START
            else -> RouteTrigger.COLD_START
        }
        if (trigger == RouteTrigger.COLD_START) coldStartDone = true
        val carry = carried
        val chosen = choice()
        launch(Plan(chosen, policy.ladder(chosen, trigger), rung = 0, patience = carry?.patience ?: 1, unreachable = carry?.unreachable == true))
        _status.value
    }

    /**
     * The person's choice changed. A client that runs direct stays so; one on the bridge the choice
     * names stays on it; any other is started again from the top of the new ladder. A no-op while nothing runs: the next [start] reads the saved choice.
     */
    suspend fun reroute(choice: TorBridgeChoice) = lifecycle.withLock {
        val running = session ?: return@withLock
        withContext(NonCancellable) { switchChoice(running, choice) }
    }

    private suspend fun switchChoice(running: Session, choice: TorBridgeChoice) {
        if (running.choice == choice) return
        val fits = running.route == choice.bridge || (running.route == TorBridgeSetting.None && choice.webtunnel == null && !choice.unreadableLines)
        if (!fits) {
            relaunch(Plan(choice, policy.ladder(choice, RouteTrigger.START), rung = 0))
            return
        }
        // The running route is the first rung of a fresh round, so its verdict is not taken for the last one
        running.choice = choice
        running.ladder = listOf(running.route) + policy.ladder(choice, RouteTrigger.START).filter { it != running.route }
        running.rung = 0
        running.patience = 1
        running.watch.patience = 1
        running.unreachable = false
        running.interrupted = false
        publishRoute()
    }

    /**
     * Records that [hold] wants Tor to run, from now until [release] of it, [stop] or [wipe]. A
     * caller that starts Tor passes its hold to [start] instead; this one is for a hold without a start.
     */
    fun hold(hold: TorHold) {
        holds.add(hold)
        // A hold that keeps the client awake wakes one that the background put to sleep
        if (hold in AWAKE_HOLDS && dormant) applyDormancy()
    }

    /**
     * Ends [hold]. The client stops when that was the last hold, and goes on while another holds it.
     * A [hold] that was not held changes nothing.
     */
    suspend fun release(hold: TorHold) = lifecycle.withLock {
        if (!holds.remove(hold)) return@withLock
        if (holds.isEmpty()) {
            withContext(NonCancellable) { shutDown(wipe = false) }
        } else if (hold in AWAKE_HOLDS && dormant) {
            applyDormancy()
        }
    }

    /** Ends the session and keeps its state on disk, and drops every hold. A no-op when nothing runs. */
    suspend fun stop() = lifecycle.withLock {
        holds.clear()
        withContext(NonCancellable) { shutDown(wipe = false) }
    }

    /**
     * The app session ended (lock, logout): drops every hold the session took, and stops the client unless
     * the closed app's wake stream or log read still holds it. Those two outlive the session on purpose:
     * the stay-connected stream and the 30-minute pass are how a closed app hears of a message.
     */
    suspend fun endSession() = lifecycle.withLock {
        holds.retainAll(setOf(TorHold.WAKE, TorHold.WAKE_STREAM))
        if (holds.isEmpty()) withContext(NonCancellable) { shutDown(wipe = false) } else publishRoute()
    }

    /**
     * Ends the session and deletes the Tor state and cache. Safe in a process that never started
     * Tor; idempotent. When the native wipe fails, the directories are deleted here instead.
     */
    suspend fun wipe() = lifecycle.withLock {
        holds.clear()
        policy.forget()
        carried = null
        withContext(NonCancellable) { shutDown(wipe = true) }
    }

    /**
     * Sleeps a running client in the background and wakes it on resume. Remembered for the next
     * [start]. Held off while [TorHold.MAIN] is held: the sleep is applied when that hold ends.
     */
    fun setDormant(dormant: Boolean) {
        this.dormant = dormant
        applyDormancy()
    }

    /** The client sleeps when the app asked for it and none of the main account, a payment request or the wake-log read or the wake stream holds it awake. */
    private fun asleep() = dormant && holds.none { it in AWAKE_HOLDS }

    private fun applyDormancy() {
        val current = session ?: return
        val sleeping = asleep()
        resting.value = sleeping || !network.online.value
        try {
            engine.setDormant(sleeping)
        } catch (e: TorEngineException) {
            Logger.w(TAG, "Dormant not applied: ${e.code}")
        }
        // A network change that came while asleep is applied at the wake
        if (!sleeping && current.stale) scope.launch { relaunchStale(current) }
    }

    /** The route the running client was started with, or null while none runs. */
    val runningBridges: TorBridgeSetting? get() = session?.route

    override suspend fun openPort(isolationKey: String): TorPort {
        val current = session ?: throw TorNotRunningException()
        require(isolationKey.isNotBlank()) { "The isolation key is blank" }
        val nativeKey = nativeIsolationKey(isolationKey)
        val port = engine.openPort(nativeKey)
        // The session can end while the port opens; a port of an ended one would dial nothing real
        if (session !== current) throw TorNotRunningException()
        return TorPort(port, current.generation, nativeKey)
    }

    override fun closePort(isolationKey: String) {
        if (session == null) return
        try {
            engine.closePort(nativeIsolationKey(isolationKey))
        } catch (e: TorEngineException) {
            Logger.w(TAG, "Port not closed: ${e.code}")
        }
    }

    override fun isCurrent(port: TorPort): Boolean = session?.generation == port.generation

    override fun socksLogin(port: TorPort): PasswordAuthentication {
        if (!isCurrent(port)) throw TorNotRunningException()
        return PasswordAuthentication(port.username, engine.proxySecret().toCharArray())
    }

    private suspend fun launch(plan: Plan) {
        val route = plan.ladder[plan.rung]
        val generation = ++nextGeneration
        var transportsRun = false
        var completed = false
        try {
            _status.value = TorStatus.Bootstrapping(0)
            val bridgePlan = try {
                TorBridgePlan.of(route) { engine.builtinSnowflakeBridgeLines() }
            } catch (e: TorEngineException) {
                fail(e.code)
                return
            }
            val endpoints = try {
                bridgePlan.transports.map { transport ->
                    transportsRun = true
                    PtEndpoint(transport, transports.start(transport))
                }
            } catch (e: BridgeTransportException) {
                fail(e.code)
                return
            }
            listening = generation
            engine.setStatusListener { event -> onEngineStatus(generation, event) }
            engine.start(
                TorStartConfig(
                    stateDir = directories.state.path,
                    cacheDir = directories.cache.path,
                    onionHosts = onionHosts.hosts,
                    bridgeLines = bridgePlan.bridgeLines,
                    ptEndpoints = endpoints,
                ),
            )
            val started = Session(generation, route, transportsRun, plan)
            session = started
            DiagLog.event(DiagCode.TOR_BOOTSTRAP, DiagKey.PCT to 0, DiagKey.TRANSPORT to torTransport(route))
            carried = null
            completed = true
            publishRoute()
            if (asleep()) engine.setDormant(true)
            supervise(started)
        } catch (e: TorEngineException) {
            fail(e.code)
        } finally {
            if (!completed && session == null) {
                withContext(NonCancellable) { abandon(transportsRun) }
                carried = Carry(plan.patience, plan.unreachable)
            }
            if (!completed) publishRoute()
        }
    }

    /** Ends the session and starts the one of [plan]: the holds stay and [TorStatus.Off] is not published. Under [lifecycle]. */
    private suspend fun relaunch(plan: Plan) {
        // Before the old session ends, so nobody reads a stale Failed next to an empty route
        _status.value = TorStatus.Bootstrapping(0)
        shutDown(wipe = false, publishOff = false)
        launch(plan)
    }

    private fun isLive(s: Session) = session === s && holds.isNotEmpty()

    private fun publishRoute() {
        val s = session
        resting.value = s != null && (asleep() || !network.online.value)
        _route.value = if (s == null) {
            TorRoute.NONE
        } else {
            TorRoute(s.route, offline = !network.online.value, unreachable = s.unreachable)
        }
    }

    private sealed interface Event {
        data class Status(val status: TorStatus) : Event
        data object Tick : Event
        data object Online : Event
        data object NetworkChanged : Event
    }

    /** One coroutine per session: its inputs are the status, the clock, the online flag and the network changes, and nothing it asks of the network. */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    private fun supervise(s: Session) {
        val clock = combine(_status.map { it is TorStatus.Ready }, resting) { ready, rest -> ready || rest }.distinctUntilChanged().flatMapLatest { still ->
            if (still) {
                emptyFlow()
            } else {
                flow {
                    while (true) {
                        delay(AppConstants.Tor.TICK_MS)
                        emit(Event.Tick)
                    }
                }
            }
        }
        s.job = scope.launch {
            merge(
                _status.map { Event.Status(it) },
                clock,
                network.online.map { Event.Online },
                network.changes.debounce(AppConstants.Tor.NETWORK_SETTLE_MS).map { Event.NetworkChanged },
            ).collect { event ->
                when (event) {
                    is Event.Status -> {
                        s.watch.onStatus(event.status)
                        if (event.status == TorStatus.Ready) onReady(s)
                    }
                    Event.Tick -> {
                        s.watch.tick(AppConstants.Tor.TICK_MS, network.online.value, asleep())
                        if (s.watch.isBlocked) onBlocked(s)
                    }
                    Event.Online -> {
                        // Back online on the same network: Arti's stall was about the time without one
                        if (network.online.value) {
                            s.watch.restartWindow()
                        } else if (s.rung > 0) {
                            s.interrupted = true
                        }
                        publishRoute()
                    }
                    Event.NetworkChanged -> onNetworkChanged(s)
                }
            }
        }
    }

    private suspend fun onReady(s: Session) = lifecycle.withLock {
        if (!isLive(s)) return@withLock
        policy.onReady(s.route, s.directBlocked)
        s.watch.patience = 1
        s.patience = 1
        if (s.unreachable) {
            s.unreachable = false
            publishRoute()
        }
    }

    private suspend fun onBlocked(s: Session) = lifecycle.withLock {
        if (!isLive(s) || _status.value == TorStatus.Ready) return@withLock
        if (s.route == TorBridgeSetting.None) lastDirectVerdictAt = clock()
        Logger.i(TAG, "Route blocked: ${s.route.kindName()} by ${s.watch.trigger} after ${s.watch.activeSeconds} s")
        // A direct route that had worked and then stalled is no proof that direct is blocked, so a bridge is not remembered for it
        val directBlocked = s.directBlocked || (s.route == TorBridgeSetting.None && !s.watch.hasBeenReady)
        val plan = if (s.rung + 1 < s.ladder.size) {
            Plan(s.choice, s.ladder, s.rung + 1, s.patience, s.unreachable, directBlocked, s.interrupted)
        } else {
            val patience = minOf(s.patience * 2, AppConstants.Tor.PATIENCE_MAX)
            // A round that lost the network after a route had been judged says nothing of them all together
            val unreachable = s.unreachable || !s.interrupted
            Plan(s.choice, policy.ladder(s.choice, RouteTrigger.ROUND, directRecent()), rung = 0, patience = patience, unreachable = unreachable)
        }
        withContext(NonCancellable) { relaunch(plan) }
    }

    private suspend fun onNetworkChanged(s: Session) = lifecycle.withLock {
        if (!isLive(s)) return@withLock
        if (asleep()) {
            s.stale = true
            return@withLock
        }
        withContext(NonCancellable) { relaunch(Plan(s.choice, policy.ladder(s.choice, RouteTrigger.NETWORK_CHANGED, directRecent()), rung = 0)) }
    }

    /** Direct was judged blocked less than [AppConstants.Tor.NETWORK_PROBE_FLOOR_MS] ago: a network change does not try it again yet. */
    private fun directRecent() = lastDirectVerdictAt?.let { clock() - it < AppConstants.Tor.NETWORK_PROBE_FLOOR_MS } == true

    private suspend fun relaunchStale(s: Session) = lifecycle.withLock {
        if (!isLive(s) || !s.stale || asleep()) return@withLock
        // A short pass that wakes the client never spends its budget on a direct attempt
        val awake = holds.filter { it in AWAKE_HOLDS }
        val trigger = if (awake.isNotEmpty() && awake.all { it == TorHold.WAKE }) RouteTrigger.WAKE_ONLY else RouteTrigger.NETWORK_CHANGED
        withContext(NonCancellable) { relaunch(Plan(s.choice, policy.ladder(s.choice, trigger, directRecent()), rung = 0)) }
    }

    /** What a start that did not finish leaves behind: no listener, no transport. The status was set by the caller, or is [TorStatus.Off] after a cancel. */
    private suspend fun abandon(transportsRun: Boolean) {
        listening = 0L
        try {
            engine.setStatusListener(null)
        } catch (e: TorEngineException) {
            Logger.w(TAG, "Listener not removed: ${e.code}")
        }
        if (transportsRun) stopTransports()
        if (_status.value !is TorStatus.Failed) _status.value = TorStatus.Off
    }

    private fun fail(code: String): TorStatus {
        Logger.w(TAG, "Tor did not start: $code")
        DiagLog.event(DiagCode.TOR_FAIL, DiagKey.REASON to torReason(code))
        return TorStatus.Failed(code).also { _status.value = it }
    }

    private fun onEngineStatus(generation: Long, event: TorStatus) {
        // Off is the controller's own word; the client says it once, when the listener is set
        if (listening != generation || event == TorStatus.Off) return
        when (event) {
            TorStatus.Ready -> session?.let { DiagLog.event(DiagCode.TOR_BOOTSTRAP, DiagKey.PCT to FULL_PERCENT, DiagKey.TRANSPORT to torTransport(it.route)) }
            is TorStatus.Failed -> DiagLog.event(DiagCode.TOR_FAIL, DiagKey.REASON to torReason(event.reason))
            else -> Unit
        }
        _status.value = event
    }

    private suspend fun shutDown(wipe: Boolean, publishOff: Boolean = true) {
        val ended = session
        session = null
        listening = 0L
        ended?.job?.cancel()
        if (ended != null) {
            try {
                engine.setStatusListener(null)
            } catch (e: TorEngineException) {
                Logger.w(TAG, "Listener not removed: ${e.code}")
            }
        }
        try {
            when {
                wipe && ended != null -> engine.wipe()
                // A process that never started Tor and has no Tor directory has nothing to wipe, and loads no native code
                wipe && directories.root.exists() -> engine.wipePaths(directories.state.path, directories.cache.path)
                !wipe && ended != null -> engine.stop()
            }
        } catch (e: TorEngineException) {
            Logger.w(TAG, "Tor ${if (wipe) "wipe" else "stop"} failed: ${e.code}")
        }
        if (ended?.transportsRun == true) stopTransports()
        // The native wipe leaves no file; this is the backstop for a library that did not load
        if (wipe && !directories.root.deleteRecursively()) Logger.w(TAG, "The Tor directory was not deleted")
        if (publishOff) {
            _status.value = TorStatus.Off
            publishRoute()
        }
    }

    private suspend fun stopTransports() {
        try {
            transports.stopAll()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Transports not stopped: ${e.javaClass.simpleName}")
        }
    }

    private class Carry(val patience: Int, val unreachable: Boolean)

    /** What a launch is for: the ladder, the rung to run, and what the round has learned so far. */
    private class Plan(
        val choice: TorBridgeChoice,
        val ladder: List<TorBridgeSetting>,
        val rung: Int,
        val patience: Int = 1,
        val unreachable: Boolean = false,
        val directBlocked: Boolean = false,
        val interrupted: Boolean = false,
    )

    private class Session(val generation: Long, val route: TorBridgeSetting, val transportsRun: Boolean, plan: Plan) {
        // Everything below but the watch is read and written under the controller's lifecycle lock
        var choice = plan.choice
        var ladder = plan.ladder
        var rung = plan.rung
        var patience = plan.patience
        var unreachable = plan.unreachable
        val directBlocked = plan.directBlocked

        /** The phone lost its network after a route of this round had been judged. */
        @Volatile
        var interrupted = plan.interrupted
        val watch = TorRouteWatch(route, plan.patience)

        @Volatile
        var stale = false

        @Volatile
        var job: Job? = null
    }

    private companion object {
        const val TAG = "TorController"
        const val CODE_NO_ONION_HOSTS = "no_onion_hosts"
        private const val FULL_PERCENT = 100

        /** The holds that keep a client awake in the background: a pass of the closed app must not read the log through a sleeping client. */
        val AWAKE_HOLDS = setOf(TorHold.MAIN, TorHold.PAY, TorHold.WAKE, TorHold.WAKE_STREAM, TorHold.DIAG, TorHold.RING)
    }
}

/**
 * Where the session runs. [via] is null while nothing runs; [offline] is a phone with no network; [unreachable] is a
 * full round of routes that all failed, the network there throughout.
 */
data class TorRoute(val via: TorBridgeSetting?, val offline: Boolean, val unreachable: Boolean) {
    companion object {
        val NONE = TorRoute(via = null, offline = false, unreachable = false)
    }
}

internal fun TorBridgeSetting.kindName(): String = when (this) {
    TorBridgeSetting.None -> "direct"
    TorBridgeSetting.Snowflake -> "snowflake"
    is TorBridgeSetting.Webtunnel, TorBridgeSetting.Unreadable -> "webtunnel"
}

/** Why Tor runs: what asks for it with [TorController.hold]. */
enum class TorHold {
    /** A whistle that is not closed, or one being started ([com.nyx.nyxchat.data.whistle.WhistleLinks]); held until the session ends. */
    WHISTLES,

    /** A mailbox of the maximum anonymity mode ([com.nyx.nyxchat.data.whistle.MailboxLinks]); held until the session ends. */
    MAILBOXES,

    /** The signed directory or a logo being fetched ([com.nyx.nyxchat.data.directory.TorDirectoryTransport]); held until the session ends. */
    DIRECTORY,

    /** The Tor settings screen, from its own start until the person leaves it. */
    SETTINGS,

    /**
     * The main account while "Use Tor for all chats" is on ([com.nyx.nyxchat.data.websocket.OnionMediatorDialer]):
     * held from the first onion dial of a session until the session ends or the person turns the
     * route off, and it keeps the client awake in the background.
     */
    MAIN,

    /** An issuer request of the subscription tokens ([com.nyx.nyxchat.data.pay.TorPayRoute]); held for the length of the request, and for a short window after bridges were needed. It keeps a sleeping client awake like [MAIN]. */
    PAY,

    /** The closed-app wake-log read ([com.nyx.nyxchat.data.wake.WakeLogPass]), for the length of one pass. */
    WAKE,

    /** The wake stream the stay-connected service keeps open ([com.nyx.nyxchat.data.wake.WakeLogFollower]), until it stops. */
    WAKE_STREAM,

    /** The upload of a diagnostic report the person sent ([com.nyx.nyxchat.data.diag.DiagUploader]), for the length of one pass. */
    DIAG,

    /** A ring the person answered ([RingTorWarmup]), from the tap until the call is read or the ring is over. */
    RING,
}

/**
 * The key navia-tor sees for the caller's [isolationKey]: the lowercase hex SHA-256 of its UTF-8
 * bytes, 64 characters whatever the length of the key. The same key gives the same value, so the
 * same port, and two keys do not share one.
 */
internal fun nativeIsolationKey(isolationKey: String): String = MessageDigest.getInstance("SHA-256").digest(isolationKey.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/** Where the client keeps its state and cache: `noBackupFilesDir/tor/{state,cache}`, never backed up. */
internal class TorDirectories(val root: File, val state: File, val cache: File) {
    companion object {
        fun under(noBackupFilesDir: File): TorDirectories {
            val root = File(noBackupFilesDir, "tor")
            return TorDirectories(root, File(root, "state"), File(root, "cache"))
        }
    }
}

/**
 * An open loopback port and the session it belongs to; it ends with the session. [username] is the
 * key the native client knows the port by, the SOCKS username of every connection to it.
 */
class TorPort internal constructor(val number: Int, internal val generation: Long, internal val username: String) {
    override fun toString(): String = "TorPort($number)"
}

/** What [TorHttp] needs of the controller; a test hands in its own. */
interface TorPorts {
    /**
     * The SOCKS5 port of [isolationKey]'s own circuits.
     *
     * @throws TorNotRunningException when no session runs.
     * @throws TorEngineException when the native client refuses the port (`too_many_ports`, ...).
     */
    suspend fun openPort(isolationKey: String): TorPort

    fun closePort(isolationKey: String)

    /** Whether the session that opened [port] still runs. */
    fun isCurrent(port: TorPort): Boolean

    /**
     * The SOCKS5 username and password of [port] now: its key and the session's secret, which is
     * new on every start. A caller hands it to one connection and drops it; it never keeps it.
     *
     * @throws TorNotRunningException when the session of [port] has ended.
     * @throws TorEngineException when the native client has no secret (`not_started`).
     */
    fun socksLogin(port: TorPort): PasswordAuthentication
}

/** A Tor call that needs a running client came while none was. */
class TorNotRunningException : IllegalStateException("Tor is not running")
