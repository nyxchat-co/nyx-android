package com.nyx.nyxchat.domain.tor.usecase

import com.nyx.nyxchat.domain.rebind.RebindProgress
import com.nyx.nyxchat.domain.rebind.RebindProgressSource
import com.nyx.nyxchat.domain.tor.model.InvalidTorBridgesException
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.TorBridgeConfig
import com.nyx.nyxchat.domain.tor.model.TorRouteState
import com.nyx.nyxchat.domain.tor.model.TorScreen
import com.nyx.nyxchat.domain.tor.model.TorState
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.tor.repository.TorRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Where Tor stands, now and on every change. */
class ObserveTorStateUseCase @Inject constructor(private val repository: TorRepository) {
    operator fun invoke(): Flow<TorState> = repository.state
}

/** The saved bridge choice. */
class GetTorBridgesUseCase @Inject constructor(private val repository: TorRepository) {
    operator fun invoke(): TorBridgeConfig = repository.bridges()
}

/** The route Tor runs on, now and on every change. */
class ObserveTorRouteUseCase @Inject constructor(private val repository: TorRepository) {
    operator fun invoke(): Flow<TorRouteState> = repository.route
}

/**
 * Saves a bridge choice and moves a running Tor to it, so a new bridge line takes effect at once. The choice is the person's own action on the Tor screen.
 */
class ApplyTorBridgesUseCase @Inject constructor(private val repository: TorRepository) {
    /** @throws InvalidTorBridgesException when [config] is refused; nothing is saved then. */
    suspend operator fun invoke(config: TorBridgeConfig) = repository.applyBridges(config)
}

/** Starts Tor with the saved choice. */
class StartTorUseCase @Inject constructor(private val repository: TorRepository) {
    suspend operator fun invoke(screen: TorScreen) = repository.start(screen)
}

/** The Tor screen is left: Tor stops unless a whistle or the organisations' list still needs it. */
class ReleaseTorUseCase @Inject constructor(private val repository: TorRepository) {
    suspend operator fun invoke(screen: TorScreen) = repository.release(screen)
}

/** Stops Tor and deletes its saved state on this phone. */
class ResetTorUseCase @Inject constructor(private val repository: TorRepository) {
    suspend operator fun invoke() = repository.reset()
}

/** Whether all chats go through Tor, now and on every change: the Tor and Maximum levels. */
class ObserveTorForAllUseCase @Inject constructor(private val repository: MediatorRouteRepository) {
    operator fun invoke(): Flow<Boolean> = repository.torForAll
}

/** Whether this build can offer the levels above standard at all. */
class IsTorForAllAvailableUseCase @Inject constructor(private val repository: MediatorRouteRepository) {
    operator fun invoke(): Boolean = repository.isAvailable
}

/** The privacy level, now and on every change. */
class ObservePrivacyLevelUseCase @Inject constructor(private val repository: MediatorRouteRepository) {
    operator fun invoke(): StateFlow<PrivacyLevel> = repository.privacyLevel
}

/** How many of the existing direct chats have moved to mailboxes. */
class GetRebindProgressUseCase @Inject constructor(private val source: RebindProgressSource) {
    suspend operator fun invoke(): RebindProgress = source.progress()
}
