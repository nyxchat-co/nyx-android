package com.nyx.nyxchat.di

import android.content.Context
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.nyx.nyxchat.data.pay.play.PlayBilling
import com.nyx.nyxchat.data.push.FirebasePushTokenClient
import com.nyx.nyxchat.data.push.GooglePlayServicesProbe
import com.nyx.nyxchat.data.push.PlayServicesProbe
import com.nyx.nyxchat.data.push.PushTokenClient
import com.nyx.nyxchat.data.repository.FlexibleUpdateRepositoryImpl
import com.nyx.nyxchat.data.repository.InAppUpdateRepositoryImpl
import com.nyx.nyxchat.domain.pay.FreeMonth
import com.nyx.nyxchat.domain.pay.PlayStore
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateRepository
import com.nyx.nyxchat.domain.version.repository.InAppUpdateRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * What the play build binds to Google: Firebase push, Play Billing and Play's in-app update (the foss build's
 * counterpart is `FossModule`). The update manager is provided unscoped: inject it as a `dagger.Lazy`,
 * since creating it is cheap but the first question to it contacts Google.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PlayModule {
    @Binds
    abstract fun bindPushTokenClient(impl: FirebasePushTokenClient): PushTokenClient

    @Binds
    abstract fun bindPlayServicesProbe(impl: GooglePlayServicesProbe): PlayServicesProbe

    @Binds
    abstract fun bindPlayStore(billing: PlayBilling): PlayStore

    @Binds
    @Singleton
    abstract fun bindInAppUpdateRepository(impl: InAppUpdateRepositoryImpl): InAppUpdateRepository

    @Binds
    @Singleton
    abstract fun bindFlexibleUpdateRepository(impl: FlexibleUpdateRepositoryImpl): FlexibleUpdateRepository

    companion object {
        @Provides
        fun provideFreeMonth(): FreeMonth = FreeMonth.None

        @Provides
        fun provideAppUpdateManager(@ApplicationContext context: Context): AppUpdateManager = AppUpdateManagerFactory.create(context)
    }
}
