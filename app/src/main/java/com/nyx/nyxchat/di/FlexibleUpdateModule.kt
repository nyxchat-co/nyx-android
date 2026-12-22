package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.repository.FlexibleUpdatePreferences
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateDismissals
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Binds the remembered dismissals of the flexible in-app update; the update itself is bound per flavour (`PlayModule`, `FossModule`). */
@Module
@InstallIn(SingletonComponent::class)
abstract class FlexibleUpdateModule {

    @Binds
    @Singleton
    abstract fun bindFlexibleUpdateDismissals(impl: FlexibleUpdatePreferences): FlexibleUpdateDismissals
}
