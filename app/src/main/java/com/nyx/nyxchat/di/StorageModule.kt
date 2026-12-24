package com.nyx.nyxchat.di

import android.content.Context
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.local.preferences.asKeyValueStore
import com.nyx.nyxchat.data.storage.AndroidAppDirs
import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.data.storage.DataPartitionSpace
import com.nyx.nyxchat.data.storage.DatabaseCompaction
import com.nyx.nyxchat.data.storage.RoomDatabaseCompaction
import com.nyx.nyxchat.data.storage.StoragePreferences
import com.nyx.nyxchat.data.storage.StorageRepositoryImpl
import com.nyx.nyxchat.data.storage.SystemStorageClock
import com.nyx.nyxchat.data.storage.WorkManagerStorageScheduler
import com.nyx.nyxchat.domain.backup.BackupOutdated
import com.nyx.nyxchat.domain.backup.BackupReminderNotifier
import com.nyx.nyxchat.domain.backup.BackupReminderSettings
import com.nyx.nyxchat.domain.backup.MarkBackupOutdatedUseCase
import com.nyx.nyxchat.domain.chat.ReactionUsageStore
import com.nyx.nyxchat.domain.storage.FreeSpaceSource
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.storage.StorageRepository
import com.nyx.nyxchat.domain.storage.StorageSettings
import com.nyx.nyxchat.domain.storage.StorageWorkScheduler
import com.nyx.nyxchat.ui.notification.BackupReminderNotifierImpl
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Bindings of Settings → Storage and the backup reminder. */
@Module
@InstallIn(SingletonComponent::class)
abstract class StorageModule {
    @Binds
    abstract fun bindAppDirs(impl: AndroidAppDirs): AppDirs

    @Binds
    abstract fun bindStorageRepository(impl: StorageRepositoryImpl): StorageRepository

    @Binds
    abstract fun bindDatabaseCompaction(impl: RoomDatabaseCompaction): DatabaseCompaction

    @Binds
    abstract fun bindStorageSettings(impl: StoragePreferences): StorageSettings

    @Binds
    abstract fun bindBackupReminderSettings(impl: StoragePreferences): BackupReminderSettings

    @Binds
    abstract fun bindBackupOutdated(impl: MarkBackupOutdatedUseCase): BackupOutdated

    @Binds
    abstract fun bindFreeSpaceSource(impl: DataPartitionSpace): FreeSpaceSource

    @Binds
    abstract fun bindStorageClock(impl: SystemStorageClock): StorageClock

    @Binds
    abstract fun bindStorageWorkScheduler(impl: WorkManagerStorageScheduler): StorageWorkScheduler

    @Binds
    abstract fun bindBackupReminderNotifier(impl: BackupReminderNotifierImpl): BackupReminderNotifier

    companion object {
        @Provides
        @Singleton
        fun provideStoragePreferences(@ApplicationContext context: Context): StoragePreferences = StoragePreferences(context.getSharedPreferences(StoragePreferences.FILE, Context.MODE_PRIVATE).asKeyValueStore())

        @Provides
        @Singleton
        fun provideReactionUsageStore(preferences: UserPreferences): ReactionUsageStore = preferences.reactionUsage
    }
}
