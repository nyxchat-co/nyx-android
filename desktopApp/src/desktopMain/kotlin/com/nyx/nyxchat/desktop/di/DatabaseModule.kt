package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.backup.BackupDatabase
import com.nyx.nyxchat.data.backup.DesktopBackupDatabase
import com.nyx.nyxchat.data.local.DesktopTransactionRunner
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.local.openDesktopDatabase
import com.nyx.nyxchat.desktop.security.DesktopAppDirs
import com.nyx.nyxchat.desktop.storage.OpenFiles
import com.nyx.nyxchat.domain.auth.KeyGate
import dagger.Binds
import dagger.Module
import dagger.Provides
import java.io.File
import javax.inject.Singleton

@Module
interface DatabaseModule {
    @Binds fun transactionRunner(impl: DesktopTransactionRunner): DatabaseTransactionRunner

    companion object {
        @Provides
        fun backupDatabase(database: AppDatabase): BackupDatabase = DesktopBackupDatabase(database)

        @Provides
        fun accountDao(database: AppDatabase): AccountDao = database.accountDao()

        @Provides
        @Singleton
        fun appDatabase(dirs: DesktopAppDirs, keyGate: KeyGate, open: OpenFiles): AppDatabase =
            openDesktopDatabase(File(dirs.root, AppConstants.Database.ROOM_FILE), { keyGate.dbPassphrase() }).also { database -> open.track(AutoCloseable(database::close)) }
    }
}
