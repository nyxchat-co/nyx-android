package com.nyx.nyxchat.data.network.di

import com.nyx.nyxchat.data.network.NetworkConfig
import com.nyx.nyxchat.data.network.clearnetClient
import com.nyx.nyxchat.data.network.security.ClearnetGate
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideOkHttpClient(networkConfig: NetworkConfig, gate: ClearnetGate): OkHttpClient = clearnetClient(debug = !networkConfig.shouldEnableCertificatePinning(), gate = gate)
}
