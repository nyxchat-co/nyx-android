package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.pay.IssuerFreeMonth
import com.nyx.nyxchat.data.pay.NoStore
import com.nyx.nyxchat.data.pay.PayTrialTransport
import com.nyx.nyxchat.data.pay.TrialTransport
import com.nyx.nyxchat.data.push.NoPushTokenClient
import com.nyx.nyxchat.data.push.PlayServicesProbe
import com.nyx.nyxchat.data.push.PlayServicesStatus
import com.nyx.nyxchat.data.push.PushTokenClient
import com.nyx.nyxchat.data.repository.ListedUpdateRepository
import com.nyx.nyxchat.domain.pay.FreeMonth
import com.nyx.nyxchat.domain.pay.PlayStore
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateRepository
import com.nyx.nyxchat.domain.version.repository.InAppUpdateRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * What the foss build binds where the play build binds Google (`PlayModule`): no Firebase push, no store, no Play
 * update, and Play services that are gone. A build with no store starts the free month itself.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class FossModule {
    @Binds
    abstract fun bindPushTokenClient(impl: NoPushTokenClient): PushTokenClient

    @Binds
    abstract fun bindPlayStore(impl: NoStore): PlayStore

    @Binds
    abstract fun bindFreeMonth(impl: IssuerFreeMonth): FreeMonth

    @Binds
    abstract fun bindTrialTransport(impl: PayTrialTransport): TrialTransport

    @Binds
    abstract fun bindInAppUpdateRepository(impl: ListedUpdateRepository): InAppUpdateRepository

    @Binds
    abstract fun bindFlexibleUpdateRepository(impl: ListedUpdateRepository): FlexibleUpdateRepository

    companion object {
        @Provides
        fun providePlayServicesProbe(): PlayServicesProbe = PlayServicesProbe { PlayServicesStatus.GONE }
    }
}
