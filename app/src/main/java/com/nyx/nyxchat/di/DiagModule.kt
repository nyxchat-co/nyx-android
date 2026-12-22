package com.nyx.nyxchat.di

import android.content.Context
import com.nyx.nyxchat.data.diag.CrashSlot
import com.nyx.nyxchat.data.diag.DiagCodec
import com.nyx.nyxchat.data.diag.DiagEventDao
import com.nyx.nyxchat.data.diag.DiagRepositoryImpl
import com.nyx.nyxchat.data.diag.ExitReasons
import com.nyx.nyxchat.data.diag.UniffiDiagCodec
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.domain.diag.repository.DiagRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/** The diagnostic log (`diagnostics-2026-12-12.md`): its codec, its table, the crash slot and the repository the Settings rows use. */
@Module
@InstallIn(SingletonComponent::class)
abstract class DiagModule {
    @Binds
    abstract fun bindDiagCodec(codec: UniffiDiagCodec): DiagCodec

    @Binds
    abstract fun bindDiagRepository(repository: DiagRepositoryImpl): DiagRepository

    companion object {
        @Provides
        fun provideDiagEventDao(database: AppDatabase): DiagEventDao = database.diagEventDao()

        @Provides
        @Singleton
        fun provideCrashSlot(@ApplicationContext context: Context): CrashSlot = CrashSlot(File(context.filesDir, "diag/crash"))

        @Provides
        @Singleton
        fun provideExitReasons(@ApplicationContext context: Context): ExitReasons = ExitReasons(context, File(context.filesDir, "diag/exits"))
    }
}
