package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.data.attachments.DecryptedMedia
import com.nyx.nyxchat.data.attachments.view.DesktopPictures
import javax.inject.Inject
import javax.inject.Singleton

/** The desktop hands no decrypted file to another app: what it holds outside the vault is the pictures in memory. */
@Singleton
class DesktopDecryptedMedia @Inject constructor(private val pictures: DesktopPictures) : DecryptedMedia {
    override suspend fun clear() = pictures.clear()
}
