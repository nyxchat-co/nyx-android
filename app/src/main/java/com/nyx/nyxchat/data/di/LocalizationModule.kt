package com.nyx.nyxchat.data.di

import android.content.Context
import com.nyx.nyxchat.data.localization.LocaleManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt module for localization dependencies
 */
@Module
@InstallIn(SingletonComponent::class)
object LocalizationModule {

    @Provides
    @Singleton
    fun provideLocaleManager(
        @ApplicationContext context: Context,
    ): LocaleManager = LocaleManager(context)
}
