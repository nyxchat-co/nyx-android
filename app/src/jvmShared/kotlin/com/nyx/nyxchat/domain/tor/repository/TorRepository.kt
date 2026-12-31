package com.nyx.nyxchat.domain.tor.repository

import com.nyx.nyxchat.domain.tor.model.InvalidTorBridgesException
import com.nyx.nyxchat.domain.tor.model.TorBridgeConfig
import com.nyx.nyxchat.domain.tor.model.TorRouteState
import com.nyx.nyxchat.domain.tor.model.TorScreen
import com.nyx.nyxchat.domain.tor.model.TorState
import kotlinx.coroutines.flow.Flow

/** The Tor client and its bridge choice, for the Tor settings screen. */
interface TorRepository {
    /** Where Tor stands now, and on every change. */
    val state: Flow<TorState>

    /** The saved bridge choice. */
    fun bridges(): TorBridgeConfig

    /** The route Tor runs on, and on every change. */
    val route: Flow<TorRouteState>

    /** Emits each time the phone's default network is now another one, while it is collected. */
    val networkChanges: Flow<Unit>

    /**
     * Checks [config], saves it, and moves a running Tor to it: a client that runs direct is left
     * alone. Blank text means no webtunnel lines.
     *
     * @throws InvalidTorBridgesException when the text holds a line that is no webtunnel line;
     * nothing is saved then.
     */
    suspend fun applyBridges(config: TorBridgeConfig)

    /**
     * Starts Tor with the saved choice, awake, for [screen]; a running Tor is left on its route.
     * Returns while it bootstraps.
     */
    suspend fun start(screen: TorScreen)

    /**
     * [screen] is left: ends what its [start] asked for, and nothing another screen asked for. Tor stops when nothing else needs it,
     * and goes on for a whistle that is not closed or the organisations' list.
     */
    suspend fun release(screen: TorScreen)

    /** Stops Tor and deletes what it saved on this phone. The bridge choice stays. */
    suspend fun reset()
}
