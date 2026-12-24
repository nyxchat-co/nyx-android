package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.call.WallClock
import com.nyx.nyxchat.data.directory.DirectoryClock
import com.nyx.nyxchat.data.directory.MediatorOrigin
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.pay.PayIssuerOrigin
import com.nyx.nyxchat.data.push.PushKeystore
import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.data.wake.MailboxDialer
import com.nyx.nyxchat.data.wake.MailboxScheduler
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.desktop.storage.FileAtomicBytes
import com.nyx.nyxchat.di.DirectoryCacheDir
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.backup.BackupOutdated
import com.nyx.nyxchat.domain.backup.Bip39Words
import com.nyx.nyxchat.domain.backup.RecoveryWordlist
import com.nyx.nyxchat.domain.message.schedule.ScheduleClock
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.resources.AndroidResources
import dagger.Module
import dagger.Provides
import java.io.File
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope

/** The small values the phone's modules provide from its context, here from the desktop's own folders and the build. */
@Module
object DataModule {
    @Provides
    @Singleton
    fun bip39Words(): Bip39Words = Bip39Words(AndroidResources.open("raw", R.raw.bip39_english).bufferedReader().use { it.readLines() })

    @Provides
    @Singleton
    fun recoveryWordlist(words: Bip39Words): RecoveryWordlist = RecoveryWordlist(words.list)

    @Provides
    @Singleton
    fun mediatorOrigin(): MediatorOriginConfig = MediatorOriginConfig(runCatching { MediatorOrigin.fromWebSocketUrl(BuildConfig.BASE_URL_WEBSOCKET) }.getOrNull())

    @Provides
    fun directoryClock(): DirectoryClock = DirectoryClock { System.currentTimeMillis() }

    @Provides
    @Singleton
    @DirectoryCacheDir
    fun directoryCacheDir(dirs: AppDirs): File = File(dirs.files, "directory")

    @Provides
    @Singleton
    fun mailboxScheduler(dialer: MailboxDialer, @WebSocketScope scope: CoroutineScope): MailboxScheduler = MailboxScheduler(dialer, scope)

    @Provides
    fun wallClock(): WallClock = WallClock { System.currentTimeMillis() }

    @Provides
    fun scheduleClock(): ScheduleClock = ScheduleClock { System.currentTimeMillis() }

    @Provides
    fun backupOutdated(): BackupOutdated = BackupOutdated.None

    @Provides
    fun storageClock(): StorageClock = StorageClock { System.currentTimeMillis() }

    @Provides
    @Singleton
    fun wakeTagStore(keystore: PushKeystore, dirs: AppDirs): WakeTagStore = WakeTagStore(keystore, System::currentTimeMillis, dirs, ::FileAtomicBytes)

    @Provides
    fun payIssuerOrigin(): PayIssuerOrigin = PayIssuerOrigin(BuildConfig.PAY_ISSUER_URL.trim().trimEnd('/').takeIf { it.isNotEmpty() })
}
