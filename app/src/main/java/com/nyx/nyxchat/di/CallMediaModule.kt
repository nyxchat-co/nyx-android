package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.call.PeerLinkFactory
import com.nyx.nyxchat.data.call.webrtc.WebRtcPeerLinkFactory
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Singleton

/**
 * The media engine's own bindings (`docs/protocols/calls.md`, "On the device"). `CallMediaEngine` is an `@Inject`
 * singleton; its `CallEventSink` and its registration as a `CallEffectHandler` belong to the
 * step that provides `CallManager` and its one effect collector.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class CallMediaModule {
    @Binds
    abstract fun bindPeerLinkFactory(factory: WebRtcPeerLinkFactory): PeerLinkFactory

    companion object {
        @Provides
        @Singleton
        @CallMediaDispatcher
        fun provideCallMediaDispatcher(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
    }
}
