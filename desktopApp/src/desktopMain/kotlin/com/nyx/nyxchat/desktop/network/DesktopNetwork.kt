package com.nyx.nyxchat.desktop.network

import com.nyx.nyxchat.data.tor.TorNetwork
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.net.NetworkInterface
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the app knows of the machine's network. There is no OS callback on desktop, so the interfaces are read every
 * [POLL_MS]: the default network is the set of up interfaces with a usable address, a change of that set is "the default
 * network changed" and an empty set is "offline". The reads touch no host and the addresses are only compared and hashed,
 * never stored or logged.
 *
 * Besides [TorNetwork] and [NetworkConnectivityRepository], it reports the network to the mediator socket while a session
 * is open, as the phone's liveness monitor does, and never builds the socket before one.
 */
@Singleton
class DesktopNetwork internal constructor(
    private val scope: CoroutineScope,
    private val scan: () -> Set<String>,
    private val sessionOpen: Flow<Boolean>,
    private val report: (Long?) -> Unit,
    private val pollMs: Long,
) : TorNetwork,
    NetworkConnectivityRepository {
    @Inject
    constructor(
        @ApplicationScope scope: CoroutineScope,
        auth: dagger.Lazy<AuthenticationStateManager>,
        sockets: dagger.Lazy<WebSocketManager>,
    ) : this(
        scope,
        ::usableAddresses,
        flow { emitAll(auth.get().let { it.isSetupCompleted.combine(it.isAuthenticated) { setup, authenticated -> setup && authenticated } }) },
        { handle -> sockets.get().onDefaultNetworkChanged(handle) },
        POLL_MS,
    )

    private val _online = MutableStateFlow(true)
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val _status = MutableStateFlow(NetworkStatus.CONNECTED)
    private val _connected = MutableStateFlow(true)
    private val polling = lazy { startPolling() }

    @Volatile private var open = false
    @Volatile private var handle: Long? = null

    override val online: StateFlow<Boolean> get() = _online.asStateFlow().also { polling.value }

    override val changes: Flow<Unit> get() = _changes.asSharedFlow().also { polling.value }

    override val networkStatus: StateFlow<NetworkStatus> get() = _status.asStateFlow().also { polling.value }

    override val isConnected: StateFlow<Boolean> get() = _connected.asStateFlow().also { polling.value }

    /** Follows the session: while it is open, every change of the default network goes to the mediator socket. */
    fun start() {
        polling.value
        scope.launch {
            sessionOpen.distinctUntilChanged().collect { isOpen ->
                open = isOpen
                if (isOpen) report(handle)
            }
        }
    }

    private fun startPolling() {
        val first = scan()
        handle = handleOf(first)
        publish(first.isNotEmpty())
        scope.launch {
            var previous = first
            while (true) {
                delay(pollMs)
                val now = scan()
                if (now == previous) continue
                previous = now
                handle = handleOf(now)
                publish(now.isNotEmpty())
                if (now.isNotEmpty()) _changes.tryEmit(Unit)
                if (open) report(handle)
            }
        }
    }

    private fun publish(up: Boolean) {
        _online.value = up
        _connected.value = up
        _status.value = if (up) NetworkStatus.CONNECTED else NetworkStatus.NO_CONNECTION
    }

    private fun handleOf(addresses: Set<String>): Long? = if (addresses.isEmpty()) null else addresses.sorted().joinToString("|").hashCode().toLong()

    companion object {
        const val POLL_MS = 5_000L

        private val VIRTUAL_PREFIXES = listOf("docker", "br-", "veth", "virbr", "vboxnet", "vmnet")

        internal fun usableAddresses(): Set<String> = try {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual && VIRTUAL_PREFIXES.none(it.name::startsWith) }
                .flatMap { nic -> nic.interfaceAddresses.asSequence().map { nic.name to it.address } }
                .filter { (_, address) -> !address.isLoopbackAddress && !address.isLinkLocalAddress && !address.isAnyLocalAddress }
                .map { (name, address) -> name + address.hostAddress }
                .toSet()
        } catch (e: java.io.IOException) {
            emptySet()
        }
    }
}
