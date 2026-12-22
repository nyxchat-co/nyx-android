package com.nyx.nyxchat.di

import android.content.Context
import android.os.Build
import com.nyx.nyxchat.domain.version.model.UpdateChannel
import com.nyx.nyxchat.domain.version.repository.UpdateChannelProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Provides where this install came from, which the update flows branch on. */
@Module
@InstallIn(SingletonComponent::class)
object InAppUpdateModule {
    /** Where this install came from; the system's record of it does not change while the app runs. */
    @Provides
    @Singleton
    fun provideUpdateChannelProvider(@ApplicationContext context: Context): UpdateChannelProvider {
        val channel by lazy { UpdateChannel.of(installerOf(context)) }
        return UpdateChannelProvider { channel }
    }

    @Suppress("DEPRECATION")
    private fun installerOf(context: Context): String? {
        val packageManager = context.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            packageManager.getInstallerPackageName(context.packageName)
        }
    }
}
