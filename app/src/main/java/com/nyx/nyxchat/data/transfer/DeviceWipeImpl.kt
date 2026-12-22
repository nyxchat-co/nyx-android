package com.nyx.nyxchat.data.transfer

import android.content.Context
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.wake.WakeStreamService
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.reminder.ReminderWipe
import com.nyx.nyxchat.domain.transfer.DeviceWipe
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * [DeviceWipe] on the app's private storage.
 *
 * The whistle links and Tor end first ([WhistleSession.onSessionClosed]): a link is a socket that
 * authenticates as a whistle account, and nothing of it may run once what holds the account is erased.
 * The reminders' alarms and notifications end first too: their notes go with the database. The stay-connected service stops and the wake state is cleared right after, so no notification key outlives the wipe.
 *
 * Deleted, in this order, after Navia and the database are closed:
 *  - the contents of `filesDir` (`navia.db` and its sidecar files), `noBackupFilesDir` (the
 *    attachments and the temp files), `cacheDir`, and the app's `databases/` (the Room database
 *    `nyx_encrypted.db`), `shared_prefs/` (the encrypted user preferences and the
 *    push state) and `datastore/` directories, and every `app_*` directory of the app's data
 *    directory (the WebView that shows an organisation's page keeps `app_webview` there);
 *  - then every entry of the app's Android Keystore: `nyx_kek_mac_key`, `nyx_bio_wrap_key`, `nyx_push_state_key`, the push device keys and the
 *    preferences library's master key. (`navia_seed` is not a Keystore entry. The data keys live
 *    in `nyx_keyvault.bin` under `noBackupFilesDir`, wrapped under the PIN, the duress PIN's slot
 *    that sits beside it and the `nyx_kek_mac_key` entry, so emptying that directory and deleting
 *    the entries leaves nothing that opens a copy.)
 *
 * The files go before the keys, so a process killed in between restarts with no preferences file
 * that a missing key could make unreadable.
 */
@Singleton
class DeviceWipeImpl internal constructor(
    private val closeStores: suspend () -> Unit,
    private val directories: () -> List<File>,
    private val eraseKeystore: () -> Unit,
    private val ioDispatcher: CoroutineDispatcher,
    private val endLinks: suspend () -> Unit = {},
    private val stopWork: suspend () -> Unit = {},
    private val endWake: () -> Unit = {},
    private val endReminders: () -> Unit = {},
) : DeviceWipe {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        navia: Lazy<NaviaManager>,
        database: Lazy<AppDatabase>,
        keyGate: KeyGate,
        links: Lazy<WhistleSession>,
        wakeTags: WakeTagStore,
        workHold: BackupWorkHold,
        reminders: ReminderWipe,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        closeStores = closing(navia, database, keyGate),
        directories = {
            listOfNotNull(
                context.filesDir,
                context.noBackupFilesDir,
                context.cacheDir,
                context.codeCacheDir,
                context.externalCacheDir,
                File(context.applicationInfo.dataDir, "databases"),
                File(context.applicationInfo.dataDir, "shared_prefs"),
                File(context.applicationInfo.dataDir, "datastore"),
            ) + appDirectories(File(context.applicationInfo.dataDir))
        },
        eraseKeystore = ::eraseAndroidKeystore,
        ioDispatcher = ioDispatcher,
        endLinks = { links.get().onSessionClosed() },
        stopWork = workHold::stopAll,
        endReminders = reminders::cancelAll,
        endWake = {
            // The stay-connected service is sticky and holds Tor: it stops before the keys it follows are erased
            WakeStreamService.stop(context)
            wakeTags.clear()
        },
    )

    override suspend fun wipe() = withContext(ioDispatcher) {
        // The backup write and the device transfer read what is erased below: they stop first
        try {
            stopWork()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Running work did not stop cleanly: ${e.javaClass.simpleName}")
        }
        try {
            endReminders()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The reminders did not end cleanly: ${e.javaClass.simpleName}")
        }
        try {
            endLinks()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The sockets and Tor go with the process either way; the files are erased regardless
            Logger.w(TAG, "The whistle links did not end cleanly: ${e.javaClass.simpleName}")
        }
        try {
            endWake()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The wake state did not end cleanly: ${e.javaClass.simpleName}")
        }
        try {
            closeStores()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Closing is a courtesy; the files go either way.
            Logger.w(TAG, "Stores did not close cleanly: ${e.javaClass.simpleName}")
        }
        directories().forEach { emptyDirectory(it) }
        eraseKeystore()
    }

    private fun emptyDirectory(directory: File) {
        directory.listFiles()?.forEach { child ->
            if (!child.deleteRecursively()) Logger.w(TAG, "A file was not deleted")
        }
    }

    internal companion object {
        private const val TAG = "DeviceWipe"

        /** The `app_*` directories of [dataDir], which libraries such as the WebView make for themselves. */
        fun appDirectories(dataDir: File): List<File> = dataDir.listFiles { file -> file.isDirectory && file.name.startsWith("app_") }?.toList().orEmpty()

        /**
         * Closes Navia (only when it is open) and the database (only when the key gate is open).
         * With the gate closed, building the database would be refused and logged, which marks a
         * duress erase in logcat, and there is no open database to close.
         */
        fun closing(navia: Lazy<NaviaManager>, database: Lazy<AppDatabase>, keyGate: KeyGate): suspend () -> Unit = {
            val naviaManager = navia.get()
            if (naviaManager.isInitialized()) naviaManager.close()
            if (keyGate.isOpen) database.get().close()
        }

        fun eraseAndroidKeystore() {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            keyStore.aliases().toList().forEach { alias ->
                try {
                    keyStore.deleteEntry(alias)
                } catch (e: Exception) {
                    Logger.w(TAG, "A key was not deleted: ${e.javaClass.simpleName}")
                }
            }
        }
    }
}
