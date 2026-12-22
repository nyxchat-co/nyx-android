package com.nyx.nyxchat.data.attachments.media

import java.io.InputStream

/** Makes the profile picture from a photo the user picked: a square baseline JPEG of at most 256 px and 32 768 bytes, with no metadata. */
interface AvatarMaker {
    /** The picture [source] holds, which the provider says is [sizeHint] bytes long, or null. The caller closes [source]. */
    fun make(source: InputStream, sizeHint: Long?): ByteArray?
}
