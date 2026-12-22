package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import java.net.PasswordAuthentication

/** Valid version 3 onion addresses, made from fixed keys with the checksum the Tor specification gives. */
internal object OnionFixtures {
    const val LIVE = "fc5cbqcbiwv3tdg4gt57zrsagc776cg4xsrfsprjg4lbhmouniuc6iid.onion"
    const val SPARE = "udqdm3b4sz3rjn272qojdnnzvoi7qhmucpa3drjzmncxfas26x5efuid.onion"
    const val THIRD = "enbfu2zj4s25sj7posflvikbemyhnxvlujgvtds2nnvupbwqebeewgqd.onion"

    val hosts: OnionHosts = OnionHosts.parse("$LIVE,$SPARE")

    const val WEBTUNNEL_LINE =
        "Bridge webtunnel 192.0.2.5:443 1111111111111111111111111111111111111111 url=https://example.invalid/path ver=0.0.3"
}

/** A [TorEngine] that records what the controller asks and lets a test play the native side. */
internal class FakeTorEngine : TorEngine {
    val calls = mutableListOf<String>()
    val started = mutableListOf<TorStartConfig>()
    val openedPorts = mutableMapOf<String, Int>()
    var listener: ((TorStatus) -> Unit)? = null
        private set
    var startFailure: TorEngineException? = null
    var wipeFailure: TorEngineException? = null

    /** When set, [start] waits for it, so a test can cancel or overtake a start in progress. */
    var startGate: CompletableDeferred<Unit>? = null
    var wipeGate: CompletableDeferred<Unit>? = null
    var openPortGate: CompletableDeferred<Unit>? = null

    /** Where a port opens when a test runs a listener of its own; the default counts up from 41000. */
    var portOf: ((String) -> Int)? = null
    var builtinLines = listOf("Bridge snowflake 192.0.2.3:80 FP fingerprint=FP url=https://broker.invalid/")
    private var nextPort = 41000

    companion object {
        const val MAX_KEY_BYTES = 256
        const val MAX_PORTS = 64
        const val SECRET_LENGTH = 64
    }

    override suspend fun start(config: TorStartConfig) {
        calls += "start"
        startGate?.await()
        startFailure?.let { throw it }
        started += config
        // navia-tor: 64 lowercase hex characters, a new one on every start
        secret = (++starts).toString().padStart(SECRET_LENGTH, '0')
    }

    override fun setStatusListener(listener: ((TorStatus) -> Unit)?) {
        calls += if (listener == null) "listener:null" else "listener:set"
        this.listener = listener
        // The native client reports its current status to a new listener at once
        listener?.invoke(TorStatus.Off)
    }

    override suspend fun openPort(isolationKey: String): Int {
        calls += "openPort"
        openPortGate?.await()
        // navia-tor's rules: a key of 1 to 256 bytes, 64 ports per session
        if (isolationKey.isEmpty() || isolationKey.toByteArray().size > MAX_KEY_BYTES) throw TorEngineException("invalid_isolation_key")
        if (isolationKey !in openedPorts && openedPorts.size >= MAX_PORTS) throw TorEngineException("too_many_ports")
        return openedPorts.getOrPut(isolationKey) { portOf?.invoke(isolationKey) ?: nextPort++ }
    }

    override fun closePort(isolationKey: String) {
        calls += "closePort"
        openedPorts.remove(isolationKey)
    }

    /** The secret of the running session; a start makes a new one, a stop or a wipe ends it. */
    var secret: String? = null
        private set
    private var starts = 0

    override fun proxySecret(): String = secret ?: throw TorEngineException("not_started")

    override fun setDormant(dormant: Boolean) {
        calls += "dormant:$dormant"
    }

    override suspend fun stop() {
        calls += "stop"
        openedPorts.clear()
        secret = null
    }

    override suspend fun wipe() {
        calls += "wipe"
        wipeGate?.await()
        wipeFailure?.let { throw it }
        openedPorts.clear()
        secret = null
    }

    override suspend fun wipePaths(stateDir: String, cacheDir: String) {
        calls += "wipePaths"
        wipeFailure?.let { throw it }
    }

    override fun builtinSnowflakeBridgeLines(): List<String> = builtinLines

    /** The native client reports [status]. */
    fun emit(status: TorStatus) {
        listener?.invoke(status)
    }
}

internal class FakeBridgeTransports : BridgeTransports {
    val started = mutableListOf<String>()
    var stopAllCalls = 0
    var failure: BridgeTransportException? = null
    private var nextPort = 51000

    override suspend fun start(transport: String): Int {
        failure?.let { throw it }
        started += transport
        return nextPort++
    }

    override suspend fun stopAll() {
        stopAllCalls++
    }
}

/** What [FakeSocksServer] accepts as the login of [port]: its username and the server's secret. */
internal fun fakeSocksLogin(port: TorPort) = PasswordAuthentication(port.username, FakeSocksServer.SECRET.toCharArray())

/** A [TorNetwork] a test drives: the online flag and the default-network changes. */
internal class FakeTorNetwork : TorNetwork {
    val onlineFlow = MutableStateFlow(true)
    val changeFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val online: StateFlow<Boolean> get() = onlineFlow
    override val changes: Flow<Unit> get() = changeFlow
}

/** A controller over the fakes. Its supervisor runs in a scope nothing advances, unless the test passes its own. */
internal fun torControllerOf(
    engine: TorEngine,
    directories: TorDirectories,
    hosts: OnionHosts = OnionFixtures.hosts,
    store: TorBridgeStore = TorBridgeStore(InMemoryAutoDownloadPreferences()),
    network: TorNetwork = FakeTorNetwork(),
    scope: CoroutineScope = CoroutineScope(StandardTestDispatcher()),
    levelChosen: Boolean = true,
): TorController = TorController(engine, FakeBridgeTransports(), directories, hosts, TorRoutePolicy(store), network, scope, levelChosen = { levelChosen })
