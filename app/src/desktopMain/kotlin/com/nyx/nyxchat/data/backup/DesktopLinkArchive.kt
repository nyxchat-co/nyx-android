package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.backup.RestoreRecovery
import com.nyx.nyxchat.domain.repository.DeviceEpochRepository
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.sync.PrivacyLevelFollower
import dagger.Lazy
import kotlinx.coroutines.CoroutineDispatcher
import java.io.File
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/** The archive of the desktop: the snapshot a main device sends a new linked device and the history that follows it. A backup file is neither written nor read here. */
@Singleton
class DesktopLinkArchive private constructor(private val archive: BackupArchiveImpl) : LinkArchive by archive {

    internal suspend fun recoverInterruptedRestore() = archive.recoverInterruptedRestore()

    @Inject
    constructor(
        database: BackupDatabase,
        navia: NaviaManager,
        fileStore: AttachmentFileStore,
        preferences: UserPreferences,
        accountDao: AccountDao,
        routes: MediatorRouteStore,
        privacy: dagger.Lazy<PrivacyLevelFollower>,
        userRepository: UserRepository,
        onboarding: OnboardingRepository,
        deviceEpoch: DeviceEpochRepository,
        marker: RestoreMarker,
        history: RestoredHistory,
        dirs: AppDirs,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        archiveOf(database, navia, fileStore, UserBackupPrefsStore(preferences, accountDao, routes, privacy), userRepository, onboarding, deviceEpoch, marker, history, dirs, ioDispatcher),
    )
}

/** [RestoreRecovery] of the desktop, where only the snapshot of a link is ever filed. */
@Singleton
class DesktopRestoreRecovery @Inject constructor(
    private val marker: RestoreMarker,
    // Lazy: the archive holds the database, which nothing may build before the PIN opens the gate
    private val archive: Lazy<DesktopLinkArchive>,
) : RestoreRecovery {
    override fun isPending(): Boolean = marker.isPending()

    override suspend fun recover() = archive.get().recoverInterruptedRestore()
}

private fun archiveOf(
    database: BackupDatabase,
    navia: NaviaManager,
    fileStore: AttachmentFileStore,
    prefs: BackupPrefsStore,
    userRepository: UserRepository,
    onboarding: OnboardingRepository,
    deviceEpoch: DeviceEpochRepository,
    marker: RestoreMarker,
    history: RestoredHistory,
    dirs: AppDirs,
    ioDispatcher: CoroutineDispatcher,
): BackupArchiveImpl {
    val store = NaviaBackupStore(navia)
    val crypto = BackupCrypto(store, lowRam = { false }, random = SecureRandom())
    return BackupArchiveImpl(
        BackupExporter(database, store, DiagLogBackup, crypto, fileStore::fileFor, prefs, deviceEpoch, BuildConfig.VERSION_CODE, System::currentTimeMillis, ioDispatcher),
        BackupImporter(database, store, DiagLogBackup, crypto, fileStore::fileFor, prefs, userRepository, onboarding, deviceEpoch, marker, history, { File(dirs.noBackupFiles, "restore-staging") }, System::currentTimeMillis, ioDispatcher, fileStore::hold, fileStore::release),
    )
}
