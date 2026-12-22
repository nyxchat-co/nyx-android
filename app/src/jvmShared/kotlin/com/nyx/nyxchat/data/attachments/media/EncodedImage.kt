package com.nyx.nyxchat.data.attachments.media

import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * A re-encoded picture, held in memory only (`docs/protocols/attachments.md`, "On the device": an image is encoded straight
 * into the encryptor, from memory): [size] bytes, read through [inputStream]. [close] zeroes them.
 */
class EncodedImage internal constructor(private val bytes: ByteArray, val size: Int) : AutoCloseable {
    /** The picture from its first byte; once this is closed, [size] zero bytes. */
    fun inputStream(): InputStream = ByteArrayInputStream(bytes, 0, size)

    override fun close() = bytes.fill(0)
}
