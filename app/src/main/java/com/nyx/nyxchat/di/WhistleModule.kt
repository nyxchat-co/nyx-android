package com.nyx.nyxchat.di

import android.content.Context
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.directory.DirectoryClock
import com.nyx.nyxchat.data.directory.DirectoryTransport
import com.nyx.nyxchat.data.directory.MediatorOrigin
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.directory.TorDirectoryTransport
import com.nyx.nyxchat.data.repository.DidRebindReceiver
import com.nyx.nyxchat.data.repository.DidRebindSender
import com.nyx.nyxchat.data.repository.OrgDirectoryRepositoryImpl
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl
import com.nyx.nyxchat.data.whistle.AccountSession
import com.nyx.nyxchat.data.whistle.AccountWire
import com.nyx.nyxchat.data.whistle.MailboxRegistry
import com.nyx.nyxchat.data.whistle.ReceiveDidFactoryImpl
import com.nyx.nyxchat.data.whistle.TorWhistleSocketFactory
import com.nyx.nyxchat.data.whistle.WhistleControl
import com.nyx.nyxchat.data.whistle.WhistleLinks
import com.nyx.nyxchat.data.whistle.WhistleSocketFactory
import com.nyx.nyxchat.data.whistle.WhistleWire
import com.nyx.nyxchat.domain.rebind.DidRebind
import com.nyx.nyxchat.domain.rebind.RebindProgressSource
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.domain.whistle.WhistleDids
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.domain.whistle.WhistleTransport
import com.nyx.nyxchat.domain.whistle.repository.OrgDirectoryRepository
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/**
 * Bindings for the whistle feature (`docs/protocols/whistles.md`).
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class WhistleModule {

    @Binds
    @Singleton
    abstract fun bindOrgDirectoryRepository(impl: OrgDirectoryRepositoryImpl): OrgDirectoryRepository

    @Binds
    @Singleton
    abstract fun bindWhistleRepository(impl: WhistleRepositoryImpl): WhistleRepository

    /** What the data layer sends the frames of a whistle or a mailbox through: the account's own link, never the main socket. */
    @Binds
    abstract fun bindWhistleWire(wire: AccountWire): WhistleWire

    /** What a whistle's blob grants are asked through: the whistle's own link. */
    @Binds
    abstract fun bindWhistleControl(links: WhistleLinks): WhistleControl

    /** What the screens ask of a whistle's link. */
    @Binds
    abstract fun bindWhistleTransport(links: WhistleLinks): WhistleTransport

    /** What the session's owner starts and ends the links through, whistle and mailbox. */
    @Binds
    abstract fun bindWhistleSession(session: AccountSession): WhistleSession

    /** Which DIDs no pass over several chats writes on. */
    @Binds
    abstract fun bindWhistleDids(links: WhistleLinks): WhistleDids

    /** Which DIDs the main socket's lists leave out. */
    @Binds
    abstract fun bindMailboxDids(registry: MailboxRegistry): MailboxDids

    @Binds
    abstract fun bindRebindProgress(sender: DidRebindSender): RebindProgressSource

    @Binds
    abstract fun bindGroupMoveLeave(sender: DidRebindSender): com.nyx.nyxchat.domain.rebind.GroupMoveLeave

    @Binds
    abstract fun bindChatMoves(sender: DidRebindSender): com.nyx.nyxchat.domain.rebind.ChatMoves

    @Binds
    abstract fun bindDidRebind(receiver: DidRebindReceiver): DidRebind

    @Binds
    abstract fun bindReceiveDidFactory(factory: ReceiveDidFactoryImpl): ReceiveDidFactory

    @Binds
    abstract fun bindWhistleSocketFactory(factory: TorWhistleSocketFactory): WhistleSocketFactory

    /** How the directory and the logos reach the mediator: over Tor, never the app's clearnet client. */
    @Binds
    abstract fun bindDirectoryTransport(transport: TorDirectoryTransport): DirectoryTransport

    companion object {

        private const val TAG = "WhistleModule"

        /**
         * There is deliberately no separate directory base URL to configure.
         *
         * `BASE_URL_WEBSOCKET` already names the mediator and is already pinned; deriving the
         * origin from it means a build cannot end up fetching organisation logos from a host the
         * pinning does not cover.
         *
         * Resolution failure is a value, not an exception. `BASE_URL_WEBSOCKET` comes from a
         * gitignored `.env`, so a checkout without one would otherwise throw inside the Hilt graph
         * and take down every screen in the app at first injection — including all the ones that
         * have nothing to do with whistles. A null origin degrades to "the directory is
         * unavailable", which the whistle UI already handles.
         */
        @Provides
        @Singleton
        fun provideMediatorOrigin(): MediatorOriginConfig = MediatorOriginConfig(
            origin = runCatching { MediatorOrigin.fromWebSocketUrl(BuildConfig.BASE_URL_WEBSOCKET) }
                .onFailure { Logger.e(TAG, "Mediator origin is not configured; the directory will be unavailable") }
                .getOrNull(),
        )

        @Provides
        fun provideDirectoryClock(): DirectoryClock = DirectoryClock { System.currentTimeMillis() }

        @Provides
        @Singleton
        @DirectoryCacheDir
        fun provideDirectoryCacheDir(@ApplicationContext context: Context): File = File(context.filesDir, "directory")
    }
}
