package com.nyx.nyxchat.di

import android.app.ActivityManager
import android.content.Context
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.backup.BackupArchiveImpl
import com.nyx.nyxchat.data.backup.BackupCrypto
import com.nyx.nyxchat.data.backup.BackupDatabase
import com.nyx.nyxchat.data.backup.BackupExporter
import com.nyx.nyxchat.data.backup.BackupImporter
import com.nyx.nyxchat.data.backup.BackupNaviaStore
import com.nyx.nyxchat.data.backup.BackupPrefsStore
import com.nyx.nyxchat.data.backup.DiagLogBackup
import com.nyx.nyxchat.data.backup.NaviaBackupStore
import com.nyx.nyxchat.data.backup.RestoreMarker
import com.nyx.nyxchat.data.backup.RestoredHistory
import com.nyx.nyxchat.data.backup.RoomBackupDatabase
import com.nyx.nyxchat.data.backup.UserBackupPrefsStore
import com.nyx.nyxchat.data.backup.UserRestoreMarker
import com.nyx.nyxchat.data.backup.UserRestoredHistory
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.DeviceEpochRepositoryImpl
import com.nyx.nyxchat.domain.backup.BackupArchive
import com.nyx.nyxchat.domain.backup.Bip39Words
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.backup.RecoveryWordlist
import com.nyx.nyxchat.domain.repository.DeviceEpochRepository
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import java.io.File
import java.security.SecureRandom
import javax.inject.Singleton

/** Bindings of the backup archive (`data/backup`) and the device epoch AUTH reads. */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class BackupModule {
    @Binds
    abstract fun bindBackupArchive(impl: BackupArchiveImpl): BackupArchive

    @Binds
    abstract fun bindLinkArchive(impl: BackupArchiveImpl): LinkArchive

    @Binds
    abstract fun bindBackupPrefsStore(store: UserBackupPrefsStore): BackupPrefsStore

    @Binds
    abstract fun bindRestoreMarker(marker: UserRestoreMarker): RestoreMarker

    @Binds
    abstract fun bindRestoredHistory(history: UserRestoredHistory): RestoredHistory

    @Binds
    abstract fun bindDeviceEpochRepository(repository: DeviceEpochRepositoryImpl): DeviceEpochRepository

    companion object {
        @Provides
        @Singleton
        fun provideBip39Words(@ApplicationContext context: Context): Bip39Words = Bip39Words(
            context.resources.openRawResource(R.raw.bip39_english).bufferedReader().use { it.readLines() },
        )

        @Provides
        @Singleton
        fun provideRecoveryWordlist(words: Bip39Words): RecoveryWordlist = RecoveryWordlist(words.list)

        @Provides
        @Singleton
        fun provideBackupDatabase(database: AppDatabase): BackupDatabase = RoomBackupDatabase(database)

        @Provides
        @Singleton
        fun provideBackupNaviaStore(navia: NaviaManager): BackupNaviaStore = NaviaBackupStore(navia)

        @Provides
        @Singleton
        fun provideBackupCrypto(navia: BackupNaviaStore, @ApplicationContext context: Context): BackupCrypto = BackupCrypto(
            navia = navia,
            lowRam = { (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true },
            random = SecureRandom(),
        )

        @Provides
        @Singleton
        fun provideBackupExporter(
            database: BackupDatabase,
            navia: BackupNaviaStore,
            crypto: BackupCrypto,
            fileStore: AttachmentFileStore,
            prefs: BackupPrefsStore,
            deviceEpoch: DeviceEpochRepository,
            @IoDispatcher ioDispatcher: CoroutineDispatcher,
        ): BackupExporter = BackupExporter(
            database = database,
            navia = navia,
            diag = DiagLogBackup,
            crypto = crypto,
            fileFor = fileStore::fileFor,
            prefs = prefs,
            deviceEpoch = deviceEpoch,
            appVersionCode = BuildConfig.VERSION_CODE,
            now = System::currentTimeMillis,
            ioDispatcher = ioDispatcher,
        )

        @Provides
        @Singleton
        fun provideBackupImporter(
            database: BackupDatabase,
            navia: BackupNaviaStore,
            crypto: BackupCrypto,
            fileStore: AttachmentFileStore,
            prefs: BackupPrefsStore,
            userRepository: UserRepository,
            onboarding: OnboardingRepository,
            deviceEpoch: DeviceEpochRepository,
            marker: RestoreMarker,
            history: RestoredHistory,
            @ApplicationContext context: Context,
            @IoDispatcher ioDispatcher: CoroutineDispatcher,
        ): BackupImporter = BackupImporter(
            database = database,
            navia = navia,
            diag = DiagLogBackup,
            crypto = crypto,
            fileFor = fileStore::fileFor,
            prefs = prefs,
            userRepository = userRepository,
            onboarding = onboarding,
            deviceEpoch = deviceEpoch,
            marker = marker,
            history = history,
            stagingRoot = { File(context.noBackupFilesDir, "restore-staging") },
            now = System::currentTimeMillis,
            ioDispatcher = ioDispatcher,
            holdFile = fileStore::hold,
            releaseFile = fileStore::release,
        )
    }
}
