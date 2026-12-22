package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.attachments.transfer.RoutedBlobTransfers
import com.nyx.nyxchat.data.network.ClearnetTraffic
import com.nyx.nyxchat.data.network.NetworkConfig
import com.nyx.nyxchat.data.network.clearnetClient
import com.nyx.nyxchat.data.network.security.ClearnetGate
import com.nyx.nyxchat.data.tor.BridgeTransports
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.tor.onionHostsOf
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorNetwork
import com.nyx.nyxchat.data.tor.TorPorts
import com.nyx.nyxchat.data.tor.UniffiPowSolver
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.websocket.ClearnetMediatorDialer
import com.nyx.nyxchat.data.websocket.MediatorSocketDialer
import com.nyx.nyxchat.data.websocket.OnionMediatorDialer
import com.nyx.nyxchat.data.websocket.RoutedMediatorDialer
import com.nyx.nyxchat.desktop.network.DesktopNetwork
import com.nyx.nyxchat.desktop.network.ProcessBridgeTransports
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.di.lockAwareExceptionHandler
import com.nyx.nyxchat.domain.repository.NetworkConnectivityRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import javax.inject.Singleton

/** The clearnet client, the Tor engine's ports and the mediator socket's dialer: the code of the phone's network layer, over the desktop's own network and bridge process. */
@Module
interface NetworkModule {
    @Binds fun torNetwork(impl: DesktopNetwork): TorNetwork

    @Binds fun connectivity(impl: DesktopNetwork): NetworkConnectivityRepository

    @Binds fun bridgeTransports(impl: ProcessBridgeTransports): BridgeTransports

    @Binds fun torPorts(impl: TorController): TorPorts

    @Binds fun powSolver(impl: UniffiPowSolver): PowSolver

    @Binds @IntoSet fun blobTrafficToClearnet(impl: RoutedBlobTransfers): ClearnetTraffic

    companion object {
        @Provides
        @Singleton
        fun okHttpClient(config: NetworkConfig, gate: ClearnetGate): OkHttpClient = clearnetClient(debug = !config.shouldEnableCertificatePinning(), gate = gate)

        @Provides
        @Singleton
        fun mediatorDialer(client: OkHttpClient, route: MediatorRouteStore, onion: OnionMediatorDialer): MediatorSocketDialer = RoutedMediatorDialer(
            route = route,
            clearnet = ClearnetMediatorDialer(client, BuildConfig.BASE_URL_WEBSOCKET, requirePinned = !BuildConfig.DEBUG),
            onion = onion,
        )

        @Provides
        @Singleton
        @WebSocketScope
        fun webSocketScope(): CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob() + lockAwareExceptionHandler())

        @Provides
        @Singleton
        fun onionHosts(): OnionHosts = onionHostsOf(BuildConfig.MEDIATOR_ONION_HOSTS)

        @Provides
        @Singleton
        fun mediatorRouteStore(preferences: UserPreferences): MediatorRouteStore = preferences.mediatorRoute
    }
}
