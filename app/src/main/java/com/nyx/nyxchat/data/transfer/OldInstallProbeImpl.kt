package com.nyx.nyxchat.data.transfer

import android.content.Context
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.transfer.OldInstallProbe
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import javax.inject.Inject

/**
 * [OldInstallProbe] over the app's private storage and Keystore, on the IO dispatcher. It only
 * looks; it opens no database and loads no key.
 *
 * The files are the Room database `nyx_encrypted.db` and `navia.db`, with their sidecars. The
 * entries are the Keystore aliases of an install from before the key vault: `PigeonMasterKey`,
 * `PigeonHMACKey`, `DatabaseSaltKey` and `nyx_pin_mac_key`. The vault's own entries (`nyx_kek_mac_key`
 * and the rest) are not in the list: they exist only with a vault.
 */
class OldInstallProbeImpl internal constructor(
    private val files: () -> List<File>,
    private val keystoreAliases: () -> Set<String>,
    private val ioDispatcher: CoroutineDispatcher,
) : OldInstallProbe {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        files = {
            listOf(context.getDatabasePath(AppConstants.Database.ROOM_FILE), File(context.filesDir, AppConstants.Database.NAVIA_FILE))
                .flatMap { base -> SIDECARS.map { File(base.path + it) } }
        },
        keystoreAliases = ::androidKeystoreAliases,
        ioDispatcher = ioDispatcher,
    )

    override suspend fun hasOldData(): Boolean = withContext(ioDispatcher) {
        files().any { it.exists() } || keystoreAliases().any { it in OLD_ALIASES }
    }

    internal companion object {
        private val SIDECARS = listOf("", "-wal", "-shm", "-journal")
        val OLD_ALIASES = setOf("PigeonMasterKey", "PigeonHMACKey", "DatabaseSaltKey", "nyx_pin_mac_key")

        fun androidKeystoreAliases(): Set<String> = try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.aliases().toList().toSet()
        } catch (e: Exception) {
            Logger.w("OldInstallProbe", "Keystore not listed: ${e.javaClass.simpleName}")
            emptySet()
        }
    }
}
