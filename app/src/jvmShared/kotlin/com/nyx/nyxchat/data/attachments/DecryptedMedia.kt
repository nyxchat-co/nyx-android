package com.nyx.nyxchat.data.attachments

/** What the app holds of decrypted media outside the vault: the pictures it keeps in memory and the files it handed to other apps. */
interface DecryptedMedia {
    suspend fun clear()
}
