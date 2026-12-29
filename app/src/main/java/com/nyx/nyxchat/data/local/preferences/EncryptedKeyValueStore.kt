package com.nyx.nyxchat.data.local.preferences

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.utils.logging.Logger
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.KeyStoreException

private val RETRY_WAITS_MS = listOf(150L, 500L)

/**
 * The encrypted preferences [name]. A store that does not open is tried again, since the Keystore may
 * be back a moment later. One that still does not open is emptied when there is no key vault, so
 * nothing in it can matter; with a vault it holds the lockout and the presence deadline, and the
 * failure is thrown.
 */
fun encryptedKeyValueStore(context: Context, name: String): KeyValueStore = openOrReset(
    open = { open(context, name) },
    vaultMayExist = { vaultMayExist(context.noBackupFilesDir) },
    reset = { context.deleteSharedPreferences(name) },
    wait = SystemClock::sleep,
).asKeyValueStore()

internal fun <T> openOrReset(open: () -> T, vaultMayExist: () -> Boolean, reset: () -> Unit, wait: (Long) -> Unit): T {
    RETRY_WAITS_MS.forEach { waitMs ->
        try {
            return open()
        } catch (e: Exception) {
            Logger.w("EncryptedKeyValueStore", "Encrypted preferences did not open: ${e.javaClass.simpleName}")
            wait(waitMs)
        }
    }
    return try {
        open()
    } catch (e: Exception) {
        if (vaultMayExist()) throw e
        reset()
        open()
    }
}

/** False only when neither the vault nor its temp file is there; any other answer of the file system counts as a vault. */
internal fun vaultMayExist(directory: File): Boolean = listOf(KeyVault.FILE_NAME, "${KeyVault.FILE_NAME}.tmp").any { !Files.notExists(File(directory, it).toPath()) }

/**
 * Opens the store under the master key found, and lets [MasterKey.Builder] make one only when there is
 * none: the builder takes a failed lookup for a missing key and generates a new one over it, which ends
 * every encrypted store. Up to Android 11 the lookup here hides a failure as well, so a store that has
 * content and no master key is not opened either.
 */
private fun open(context: Context, name: String): SharedPreferences {
    val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(MasterKey.DEFAULT_MASTER_KEY_ALIAS, null)
    if (key == null) {
        if (context.getSharedPreferences(name, Context.MODE_PRIVATE).all.isNotEmpty()) throw KeyStoreException("Master key not found")
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
    }
    @Suppress("DEPRECATION")
    return EncryptedSharedPreferences.create(
        name,
        MasterKey.DEFAULT_MASTER_KEY_ALIAS,
        context,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )
}
