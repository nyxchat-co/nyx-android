package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.push.PushKeystore
import com.nyx.nyxchat.data.storage.AndroidAtomicBytes
import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.data.wake.MailboxDialer
import com.nyx.nyxchat.data.wake.MailboxScheduler
import com.nyx.nyxchat.data.wake.StayConnectedRepositoryImpl
import com.nyx.nyxchat.data.wake.WakeLogClient
import com.nyx.nyxchat.data.wake.WakeLogReader
import com.nyx.nyxchat.data.wake.WakeLogScheduler
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.data.wake.WorkWakeLogScheduler
import com.nyx.nyxchat.data.whistle.MailboxChatPins
import com.nyx.nyxchat.data.whistle.MailboxLinkDialer
import com.nyx.nyxchat.domain.wake.repository.StayConnectedRepository
import com.nyx.nyxchat.domain.whistle.MailboxChatPin
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import javax.inject.Singleton

/** The wake log's reader, and the person's choice to stay connected. */
@Module
@InstallIn(SingletonComponent::class)
abstract class WakeModule {
    @Binds
    abstract fun bindWakeLogReader(client: WakeLogClient): WakeLogReader

    @Binds
    abstract fun bindWakeLogScheduler(scheduler: WorkWakeLogScheduler): WakeLogScheduler

    @Binds
    abstract fun bindStayConnectedRepository(impl: StayConnectedRepositoryImpl): StayConnectedRepository

    @Binds
    abstract fun bindMailboxDialer(dialer: MailboxLinkDialer): MailboxDialer

    @Binds
    abstract fun bindMailboxChatPin(pins: MailboxChatPins): MailboxChatPin

    companion object {
        @Provides
        @Singleton
        fun mailboxScheduler(dialer: MailboxDialer, @WebSocketScope scope: CoroutineScope): MailboxScheduler = MailboxScheduler(dialer, scope)

        @Provides
        @Singleton
        fun wakeTagStore(keystore: PushKeystore, dirs: AppDirs): WakeTagStore = WakeTagStore(keystore, System::currentTimeMillis, dirs, ::AndroidAtomicBytes)
    }
}
