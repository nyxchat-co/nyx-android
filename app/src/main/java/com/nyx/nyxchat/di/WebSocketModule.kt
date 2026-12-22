package com.nyx.nyxchat.di

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.attachments.transfer.RoutedBlobTransfers
import com.nyx.nyxchat.data.linkpreview.LinkPreviewFetcher
import com.nyx.nyxchat.data.network.ClearnetTraffic
import com.nyx.nyxchat.data.repository.MediatorDidRepositoryImpl
import com.nyx.nyxchat.data.repository.MediatorRoutingRepositoryImpl
import com.nyx.nyxchat.data.repository.WebSocketRepositoryImpl
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.websocket.ClearnetMediatorDialer
import com.nyx.nyxchat.data.websocket.InboundDeliveries
import com.nyx.nyxchat.data.websocket.MediatorSocketDialer
import com.nyx.nyxchat.data.websocket.OnionMediatorDialer
import com.nyx.nyxchat.data.websocket.RoutedMediatorDialer
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.AccountCloseChannelImpl
import com.nyx.nyxchat.domain.account.AccountCloseChannel
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import javax.inject.Singleton

/**
 * Dependency injection module for WebSocket-related components
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class WebSocketModule {
    /**
     * Binds WebSocketRepositoryImpl to WebSocketRepository interface
     */
    @Binds
    @Singleton
    abstract fun bindWebSocketRepository(webSocketRepositoryImpl: WebSocketRepositoryImpl): WebSocketRepository

    /**
     * The way a whistle link hands its deliveries to the main inbound pipeline: the manager's own
     * entry, with the link's origin on each frame.
     */
    @Binds
    abstract fun bindInboundDeliveries(webSocketManager: WebSocketManager): InboundDeliveries

    /**
     * Binds MediatorDidRepositoryImpl to MediatorDidRepository interface
     */
    @Binds
    @Singleton
    abstract fun bindMediatorDidRepository(mediatorDidRepositoryImpl: MediatorDidRepositoryImpl): MediatorDidRepository

    /**
     * Binds MediatorRoutingRepositoryImpl to MediatorRoutingRepository interface
     */
    @Binds
    @Singleton
    abstract fun bindMediatorRoutingRepository(
        mediatorRoutingRepositoryImpl: MediatorRoutingRepositoryImpl,
    ): MediatorRoutingRepository

    @Binds
    abstract fun bindAccountCloseChannel(impl: AccountCloseChannelImpl): AccountCloseChannel

    @Binds
    @IntoSet
    abstract fun bindBlobTrafficToClearnet(impl: RoutedBlobTransfers): ClearnetTraffic

    @Binds
    @IntoSet
    abstract fun bindPreviewTrafficToClearnet(impl: LinkPreviewFetcher): ClearnetTraffic

    companion object {
        /**
         * The dialer of the main socket: the onion service while the person's route is Tor, the
         * pinned clearnet host otherwise ([RoutedMediatorDialer]). A release build dials only a
         * `wss` host that a pin names.
         */
        @Provides
        @Singleton
        fun provideMediatorSocketDialer(
            client: OkHttpClient,
            route: MediatorRouteStore,
            onion: OnionMediatorDialer,
        ): MediatorSocketDialer = RoutedMediatorDialer(
            route = route,
            clearnet = ClearnetMediatorDialer(client, BuildConfig.BASE_URL_WEBSOCKET, requirePinned = !BuildConfig.DEBUG),
            onion = onion,
        )

        /**
         * Provides a coroutine scope for WebSocket operations
         * Uses SupervisorJob to prevent child failures from cancelling parent
         *
         * Its jobs (the post-connect sweeps, the handlers) read the database, and a lock can close
         * the key gate under any of them, so the scope carries the application scope's last-resort
         * handler ([lockAwareExceptionHandler]): a refusal at the lock ends the job quietly, and
         * anything else is still reported.
         */
        @Provides
        @Singleton
        @WebSocketScope
        fun provideWebSocketCoroutineScope(): CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob() + lockAwareExceptionHandler())
    }
}
