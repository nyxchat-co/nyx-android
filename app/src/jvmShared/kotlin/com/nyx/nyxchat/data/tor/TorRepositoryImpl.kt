package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.domain.tor.model.InvalidTorBridgesException
import com.nyx.nyxchat.domain.tor.model.TorBridgeConfig
import com.nyx.nyxchat.domain.tor.model.TorFailure
import com.nyx.nyxchat.domain.tor.model.TorRouteState
import com.nyx.nyxchat.domain.tor.model.TorScreen
import com.nyx.nyxchat.domain.tor.model.TorState
import com.nyx.nyxchat.domain.tor.model.TorVia
import com.nyx.nyxchat.domain.tor.repository.TorRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [TorRepository] over the [TorController] and the [TorBridgeStore]: the controller's status in the
 * words of the settings screen, and the bridge choice checked with the same [TorBridgeSetting]
 * parser the controller starts with, so a line saved here is a line it accepts.
 */
@Singleton
class TorRepositoryImpl @Inject constructor(
    private val controller: TorController,
    private val store: TorBridgeStore,
    private val network: TorNetwork,
) : TorRepository {

    // The screens that hold Tor; SETTINGS is held while any is here, unless a reset or stop dropped it. A late release of one gone must not end another's hold.
    private val screens = mutableSetOf<TorScreen>()
    private val screenHolds = Mutex()

    override val state: Flow<TorState> get() = combine(controller.status, controller.route) { status, route -> status.toState(route) }

    override val route: Flow<TorRouteState> get() = controller.route.map { it.toState() }

    override val networkChanges: Flow<Unit> get() = network.changes

    override fun bridges(): TorBridgeConfig = TorBridgeConfig(store.savedLines())

    override suspend fun applyBridges(config: TorBridgeConfig) {
        val webtunnel = if (config.webtunnelLines.isBlank()) {
            null
        } else {
            try {
                TorBridgeSetting.Webtunnel.parse(config.webtunnelLines)
            } catch (e: InvalidBridgeLineException) {
                throw InvalidTorBridgesException()
            }
        }
        val choice = TorBridgeChoice(webtunnel)
        store.save(choice)
        controller.reroute(choice)
    }

    override suspend fun start(screen: TorScreen) {
        // The screen that asks is on show: a flag left by an earlier background must not put the new client to sleep
        controller.setDormant(false)
        screenHolds.withLock { screens += screen }
        controller.start(store::choice, TorHold.SETTINGS)
    }

    override suspend fun release(screen: TorScreen) = screenHolds.withLock {
        if (screens.remove(screen) && screens.isEmpty()) controller.release(TorHold.SETTINGS)
    }

    override suspend fun reset() = controller.wipe()

    private fun TorRoute.toState() = TorRouteState(
        via = when (via) {
            null, TorBridgeSetting.None -> TorVia.DIRECT
            TorBridgeSetting.Snowflake -> TorVia.SNOWFLAKE
            is TorBridgeSetting.Webtunnel, TorBridgeSetting.Unreadable -> TorVia.WEBTUNNEL
        },
        offline = offline,
        unreachable = unreachable,
    )

    private fun TorStatus.toState(route: TorRoute): TorState = when (this) {
        TorStatus.Off -> TorState.Off
        is TorStatus.Bootstrapping -> TorState.Connecting(percent)
        TorStatus.Ready -> TorState.Connected
        is TorStatus.Failed -> TorState.Failed(failureOf(reason, route))
    }

    // Arti says "offline" when no connection succeeded, which is also what a network that drops Tor looks like: only the OS saying the phone is offline makes it offline
    private fun failureOf(code: String, route: TorRoute): TorFailure = when (code) {
        "offline" -> if (route.offline) TorFailure.OFFLINE else TorFailure.BLOCKED
        "filtered", "cant_reach_tor", "cant_bootstrap", "blocked", "bootstrap_failed" -> TorFailure.BLOCKED
        "clock_skewed" -> TorFailure.CLOCK_SKEWED
        "invalid_bridge_line", "pt_start_failed", "unsupported_transport", "listen_failed", "invalid_config" -> TorFailure.BRIDGE
        "no_onion_hosts", "library_unavailable", "client_init" -> TorFailure.UNAVAILABLE
        else -> TorFailure.OTHER
    }
}
