package com.nyx.nyxchat.domain.tor

import com.nyx.nyxchat.domain.tor.model.InvalidTorBridgesException
import com.nyx.nyxchat.domain.tor.model.TorBridgeConfig
import com.nyx.nyxchat.domain.tor.model.TorRouteState
import com.nyx.nyxchat.domain.tor.model.TorScreen
import com.nyx.nyxchat.domain.tor.model.TorState
import com.nyx.nyxchat.domain.tor.repository.TorRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * [TorRepository] in memory: the state is whatever a test sets, and every call is recorded.
 * [applyBridges] refuses text with the word "bad" in it, as the real one refuses what is no
 * webtunnel line.
 */
internal class FakeTorRepository : TorRepository {
    val current = MutableStateFlow<TorState>(TorState.Off)
    override val state: StateFlow<TorState> get() = current

    val currentRoute = MutableStateFlow(TorRouteState())
    override val route: StateFlow<TorRouteState> get() = currentRoute

    override val networkChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 8)

    var saved = TorBridgeConfig()
    val calls = mutableListOf<String>()
    val startedScreens = mutableListOf<TorScreen>()
    val releasedScreens = mutableListOf<TorScreen>()
    var failStart: Exception? = null
    var failApply: Exception? = null
    var failApplyAfterSaving = false
    var failReset: Exception? = null
    var failRelease: Exception? = null

    /** When set, [start] and [reset] wait for it, so a test can hold a call open. */
    var startGate: CompletableDeferred<Unit>? = null
    var resetGate: CompletableDeferred<Unit>? = null
    var applyGate: CompletableDeferred<Unit>? = null

    override fun bridges(): TorBridgeConfig = saved

    override suspend fun applyBridges(config: TorBridgeConfig) {
        calls += "apply"
        applyGate?.await()
        if ("bad" in config.webtunnelLines) throw InvalidTorBridgesException()
        if (failApplyAfterSaving) {
            saved = config
            throw IllegalStateException("after saving")
        }
        failApply?.let { throw it }
        saved = config
    }

    override suspend fun start(screen: TorScreen) {
        calls += "start"
        startedScreens += screen
        startGate?.await()
        failStart?.let { throw it }
    }

    override suspend fun release(screen: TorScreen) {
        calls += "release"
        releasedScreens += screen
        failRelease?.let { throw it }
    }

    override suspend fun reset() {
        calls += "reset"
        resetGate?.await()
        failReset?.let { throw it }
    }
}
