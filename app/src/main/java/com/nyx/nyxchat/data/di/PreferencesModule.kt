package com.nyx.nyxchat.data.di

import android.content.Context
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.local.preferences.encryptedKeyValueStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object PreferencesModule {
    @Provides
    @Singleton
    fun provideUserPreferences(
        @ApplicationContext context: Context,
    ): UserPreferences = UserPreferences(encryptedKeyValueStore(context, "user_prefs"))
}
