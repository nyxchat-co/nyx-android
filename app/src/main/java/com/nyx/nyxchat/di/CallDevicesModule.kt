package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.call.CallDevices
import com.nyx.nyxchat.data.call.DirectoryCallDevices
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class CallDevicesModule {

    @Binds
    @Singleton
    abstract fun bindCallDevices(impl: DirectoryCallDevices): CallDevices
}
