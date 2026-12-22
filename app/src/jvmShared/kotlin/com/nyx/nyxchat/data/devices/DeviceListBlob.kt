package com.nyx.nyxchat.data.devices

import java.nio.ByteBuffer

/** The one field of a signed device list that is read before the signature is checked: its root, which says whose key to check it with. */
internal object DeviceListBlob {

    private val MAGIC = "NYXD".toByteArray(Charsets.US_ASCII)
    private const val FORMAT = 1
    private const val ROOT_OFFSET = 4 + 1 + 4

    /** The root DID of [blob], or null when its header is not that of a device list. */
    fun rootOf(blob: ByteArray): String? {
        if (blob.size < ROOT_OFFSET + 2 || !blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC) || blob[MAGIC.size].toInt() != FORMAT) return null
        val length = ByteBuffer.wrap(blob).getShort(ROOT_OFFSET).toInt() and 0xFFFF
        if (length == 0 || blob.size < ROOT_OFFSET + 2 + length) return null
        return String(blob, ROOT_OFFSET + 2, length, Charsets.UTF_8)
    }
}
