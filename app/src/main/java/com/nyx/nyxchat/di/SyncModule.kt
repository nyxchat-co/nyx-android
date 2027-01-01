package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.devices.ContactRows
import com.nyx.nyxchat.data.devices.PhoneCapabilities
import com.nyx.nyxchat.data.sync.ContactSource
import com.nyx.nyxchat.data.sync.OwnDeviceCallWords
import com.nyx.nyxchat.data.sync.RoomSyncStore
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.data.sync.SyncStore
import com.nyx.nyxchat.domain.call.CallHandledSync
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.tor.LevelChange
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Bindings of the sync between the devices of one account. */
@Module
@InstallIn(SingletonComponent::class)
abstract class SyncModule {

    @Binds
    @Singleton
    abstract fun bindSyncStore(impl: RoomSyncStore): SyncStore

    @Binds
    @Singleton
    abstract fun bindSentSync(impl: SyncOutbox): SentSync

    @Binds
    @Singleton
    abstract fun bindCallHandledSync(impl: OwnDeviceCallWords): CallHandledSync

    @Binds
    abstract fun bindLevelChange(impl: SetPrivacyLevelUseCase): LevelChange

    @Binds
    @Singleton
    abstract fun bindContactSource(impl: ContactRows): ContactSource

    @Binds
    @Singleton
    abstract fun bindPlatformCapabilities(impl: PhoneCapabilities): PlatformCapabilities
}
