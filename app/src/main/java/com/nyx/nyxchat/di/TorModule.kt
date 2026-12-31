package com.nyx.nyxchat.di

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.tor.BridgeTransports
import com.nyx.nyxchat.data.tor.DefaultTorNetwork
import com.nyx.nyxchat.data.tor.MediatorRouteRepositoryImpl
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.NaviaPtBridgeTransports
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorNetwork
import com.nyx.nyxchat.data.tor.TorPorts
import com.nyx.nyxchat.data.tor.TorRepositoryImpl
import com.nyx.nyxchat.data.tor.UniffiPowSolver
import com.nyx.nyxchat.data.tor.onionHostsOf
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.tor.repository.TorRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Bindings for Tor, the transport of anonymous whistles (`docs/protocols/whistles.md`).
 *
 * [TorController] and `TorHttp` build themselves; this module gives them the onion hosts and
 * lets a caller ask for the ports by interface.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class TorModule {

    @Binds
    abstract fun bindTorPorts(controller: TorController): TorPorts

    @Binds
    abstract fun bindTorNetwork(network: DefaultTorNetwork): TorNetwork

    @Binds
    abstract fun bindBridgeTransports(transports: NaviaPtBridgeTransports): BridgeTransports

    @Binds
    abstract fun bindTorRepository(repository: TorRepositoryImpl): TorRepository

    @Binds
    abstract fun bindMediatorRouteRepository(repository: MediatorRouteRepositoryImpl): MediatorRouteRepository

    @Binds
    abstract fun bindMaxAnonymityMode(store: com.nyx.nyxchat.data.tor.MediatorRouteStore): com.nyx.nyxchat.domain.tor.MaxAnonymityMode

    @Binds
    abstract fun bindMainSocketSettler(useCase: com.nyx.nyxchat.domain.websocket.usecase.SettleMainSocketUseCase): com.nyx.nyxchat.domain.websocket.MainSocketSettler

    @Binds
    abstract fun bindMailboxOutbox(useCase: com.nyx.nyxchat.domain.whistle.usecase.FlushMailboxOutboxUseCase): com.nyx.nyxchat.domain.whistle.MailboxOutbox

    @Binds
    abstract fun bindMailboxRetries(useCase: com.nyx.nyxchat.domain.message.usecase.RetryFailedMessagesUseCase): com.nyx.nyxchat.domain.whistle.MailboxRetries

    @Binds
    abstract fun bindMailboxLinkState(links: com.nyx.nyxchat.data.whistle.MailboxLinks): com.nyx.nyxchat.domain.whistle.MailboxLinkState

    @Binds
    abstract fun bindPowSolver(solver: UniffiPowSolver): PowSolver

    companion object {
        /**
         * The onion addresses of the mediator this build carries, `BuildConfig.MEDIATOR_ONION_HOSTS`.
         * See [onionHostsOf] for what a bad value does.
         */
        @Provides
        @Singleton
        fun provideOnionHosts(): OnionHosts = onionHostsOf(BuildConfig.MEDIATOR_ONION_HOSTS)

        /** The person's route for the main account, read once when the encrypted preferences open ([MediatorRouteStore]). */
        @Provides
        @Singleton
        fun provideMediatorRouteStore(preferences: UserPreferences): MediatorRouteStore = preferences.mediatorRoute
    }
}
