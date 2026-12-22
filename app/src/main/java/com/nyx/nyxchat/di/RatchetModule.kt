package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.DeviceLists
import com.nyx.nyxchat.data.prekey.InviteKeyDirectory
import com.nyx.nyxchat.data.prekey.InviteSlotDirectory
import com.nyx.nyxchat.data.prekey.MediatorInviteKeys
import com.nyx.nyxchat.data.prekey.MediatorInviteSlots
import com.nyx.nyxchat.data.ratchet.RatchetCryptoProvider
import com.nyx.nyxchat.data.ratchet.RatchetEngineCleanup
import com.nyx.nyxchat.data.ratchet.RatchetPeerDirectory
import com.nyx.nyxchat.data.ratchet.RatchetSessionsImpl
import com.nyx.nyxchat.data.ratchet.RoomRatchetPeerDirectory
import com.nyx.nyxchat.data.ratchet.SessionRatchetCryptoProvider
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.ratchet.RatchetSessions
import com.nyx.nyxchat.domain.repository.DeviceListsRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/**
 * Bindings of the pairwise Olm ratchet: the engine provider, built
 * from the key gate and dropped at the lock, and the directory the ratchet asks who a DID's peers are.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class RatchetModule {

    @Binds
    @Singleton
    abstract fun bindRatchetCryptoProvider(impl: SessionRatchetCryptoProvider): RatchetCryptoProvider

    @Binds
    @IntoSet
    abstract fun bindRatchetEngineCleanup(cleanup: RatchetEngineCleanup): AppLockCleanup

    @Binds
    @Singleton
    abstract fun bindRatchetSessions(impl: RatchetSessionsImpl): RatchetSessions

    @Binds
    @Singleton
    abstract fun bindInviteKeyDirectory(impl: MediatorInviteKeys): InviteKeyDirectory

    @Binds
    @Singleton
    abstract fun bindInviteSlotDirectory(impl: MediatorInviteSlots): InviteSlotDirectory

    @Binds
    @Singleton
    abstract fun bindRatchetPeerDirectory(impl: RoomRatchetPeerDirectory): RatchetPeerDirectory

    @Binds
    @Singleton
    abstract fun bindDeviceListsRepository(impl: DeviceLists): DeviceListsRepository

    @Binds
    @Singleton
    abstract fun bindPeerDevices(impl: DeviceDirectory): PeerDevices
}
