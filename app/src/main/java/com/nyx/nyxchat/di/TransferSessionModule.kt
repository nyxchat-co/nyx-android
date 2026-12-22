package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.repository.AccountSupersededRepositoryImpl
import com.nyx.nyxchat.data.security.AndroidDeviceTraces
import com.nyx.nyxchat.data.transfer.AppRestarterImpl
import com.nyx.nyxchat.data.transfer.DeviceWipeImpl
import com.nyx.nyxchat.data.transfer.ErasedNoticeStoreImpl
import com.nyx.nyxchat.data.transfer.OldInstallProbeImpl
import com.nyx.nyxchat.data.transfer.RestoreRecoveryImpl
import com.nyx.nyxchat.data.transfer.SocketHoldImpl
import com.nyx.nyxchat.data.transfer.TransferForegroundImpl
import com.nyx.nyxchat.data.transfer.TransferSessionsImpl
import com.nyx.nyxchat.data.transfer.WipeMarkerImpl
import com.nyx.nyxchat.domain.backup.RestoreRecovery
import com.nyx.nyxchat.domain.repository.AccountSupersededRepository
import com.nyx.nyxchat.domain.security.DeviceTraces
import com.nyx.nyxchat.domain.security.DuressResponse
import com.nyx.nyxchat.domain.security.DuressSession
import com.nyx.nyxchat.domain.security.DuressWipe
import com.nyx.nyxchat.domain.security.LockedDuressSession
import com.nyx.nyxchat.domain.transfer.AppRestarter
import com.nyx.nyxchat.domain.transfer.DeviceWipe
import com.nyx.nyxchat.domain.transfer.ErasedNoticeStore
import com.nyx.nyxchat.domain.transfer.OldInstallProbe
import com.nyx.nyxchat.domain.transfer.SocketHold
import com.nyx.nyxchat.domain.transfer.TransferForeground
import com.nyx.nyxchat.domain.transfer.TransferSessions
import com.nyx.nyxchat.domain.transfer.WipeMarker
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Bindings of the phone-to-phone transfer sessions, the device wipe, the duress erase and the superseded flag. */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class TransferSessionModule {
    @Binds
    abstract fun bindTransferSessions(impl: TransferSessionsImpl): TransferSessions

    @Binds
    abstract fun bindTransferForeground(impl: TransferForegroundImpl): TransferForeground

    @Binds
    abstract fun bindDeviceWipe(impl: DeviceWipeImpl): DeviceWipe

    @Binds
    abstract fun bindDeviceTraces(impl: AndroidDeviceTraces): DeviceTraces

    @Binds
    abstract fun bindDuressResponse(impl: DuressWipe): DuressResponse

    @Binds
    abstract fun bindDuressSession(impl: LockedDuressSession): DuressSession

    @Binds
    abstract fun bindAccountSupersededRepository(impl: AccountSupersededRepositoryImpl): AccountSupersededRepository

    @Binds
    abstract fun bindAppRestarter(impl: AppRestarterImpl): AppRestarter

    @Binds
    abstract fun bindErasedNoticeStore(impl: ErasedNoticeStoreImpl): ErasedNoticeStore

    @Binds
    abstract fun bindOldInstallProbe(impl: OldInstallProbeImpl): OldInstallProbe

    @Binds
    abstract fun bindWipeMarker(impl: WipeMarkerImpl): WipeMarker

    @Binds
    abstract fun bindSocketHold(impl: SocketHoldImpl): SocketHold

    @Binds
    abstract fun bindRestoreRecovery(impl: RestoreRecoveryImpl): RestoreRecovery
}
