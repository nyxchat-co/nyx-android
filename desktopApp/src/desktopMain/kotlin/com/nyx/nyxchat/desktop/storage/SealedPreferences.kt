package com.nyx.nyxchat.desktop.storage

import com.nyx.nyxchat.data.security.PinMacKey
import java.io.File
import java.security.MessageDigest

/**
 * The preference file [file] sealed under a key that [key] yields. Where the OS has no secret store
 * when the file is made, there is no device secret to mix in and the key comes from the file's name
 * alone, as the vault derives its KEK from the passphrase alone in that case; the file records that,
 * and it then guards against corruption, not against a copied disk. [onKeyStoreUnavailable] runs when
 * a file that is bound to the store cannot get its key.
 */
fun sealedPreferences(file: File, key: PinMacKey, onKeyStoreUnavailable: () -> Unit = {}): EncryptedFileKeyValueStore {
    val context = "nyx-desktop-prefs/${file.name}".toByteArray()
    return EncryptedFileKeyValueStore(
        file,
        object : SealKeys {
            override fun newFilesDeviceBound() = key.deviceBound

            override fun key(deviceBound: Boolean, create: Boolean): ByteArray {
                if (!deviceBound) return MessageDigest.getInstance("SHA-256").digest(context)
                try {
                    return (if (create) key.macCreatingKey(context) else key.macWithExistingKey(context)) ?: throw KeyStoreUnavailableException()
                } catch (e: Exception) {
                    onKeyStoreUnavailable()
                    throw e as? KeyStoreUnavailableException ?: KeyStoreUnavailableException(e)
                }
            }
        },
    )
}
