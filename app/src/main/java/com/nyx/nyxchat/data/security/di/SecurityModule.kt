package com.nyx.nyxchat.data.security.di

import android.content.Context
import com.nyx.nyxchat.data.local.preferences.SecurityPreferences
import com.nyx.nyxchat.data.local.preferences.encryptedKeyValueStore
import com.nyx.nyxchat.data.security.AndroidRootDetector
import com.nyx.nyxchat.data.security.AppIntegrityChecker
import com.nyx.nyxchat.data.security.KeyguardDeviceLockState
import com.nyx.nyxchat.data.security.RootDetector
import com.nyx.nyxchat.data.security.SecurityManager
import com.nyx.nyxchat.domain.security.DeviceLockState
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SecurityModule {
    @Provides
    @Singleton
    fun provideRootDetector(
        @ApplicationContext context: Context,
    ): RootDetector = AndroidRootDetector(context)

    @Provides
    @Singleton
    fun provideDeviceLockState(
        @ApplicationContext context: Context,
    ): DeviceLockState = KeyguardDeviceLockState(context)

    @Provides
    @Singleton
    fun provideAppIntegrityChecker(
        @ApplicationContext context: Context,
    ): AppIntegrityChecker = AppIntegrityChecker(context)

    @Provides
    @Singleton
    fun provideSecurityPreferences(
        @ApplicationContext context: Context,
    ): SecurityPreferences = SecurityPreferences(encryptedKeyValueStore(context, "security_prefs"))

    @Provides
    @Singleton
    fun provideSecurityManager(
        @ApplicationContext context: Context,
        rootDetector: RootDetector,
        appIntegrityChecker: AppIntegrityChecker,
        securityPreferences: SecurityPreferences,
    ): SecurityManager = SecurityManager(
        context = context,
        rootDetector = rootDetector,
        appIntegrityChecker = appIntegrityChecker,
        securityPreferences = securityPreferences,
    )
}
