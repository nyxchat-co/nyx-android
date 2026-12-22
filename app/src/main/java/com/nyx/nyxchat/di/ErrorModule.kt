package com.nyx.nyxchat.di

import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.error.ErrorHandlerImpl
import com.nyx.nyxchat.ui.error.QrErrorProvider
import com.nyx.nyxchat.ui.error.QrErrorProviderImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class ErrorModule {
    @Binds
    @Singleton
    abstract fun bindErrorHandler(errorHandlerImpl: ErrorHandlerImpl): ErrorHandler

    @Binds
    @Singleton
    abstract fun bindQrErrorProvider(qrErrorProviderImpl: QrErrorProviderImpl): QrErrorProvider
}
