package com.nyx.nyxchat.data.devices

import java.nio.ByteBuffer

/**
 * What is read of a signed device list without checking its signature: its root, which says whose key to check it with, and the
 * devices it names, only of a list this account signed. `"NYXD" || 0x01 || u32 version || u16 len || root || u8 n ||
 * n x (u16 len || device DID || ik[32]) || sig[64]`.
 */
internal object DeviceListBlob {

    private val MAGIC = "NYXD".toByteArray(Charsets.US_ASCII)
    private const val FORMAT = 1
    private const val ROOT_OFFSET = 4 + 1 + 4
    private const val KEY_BYTES = 32

    /** The root DID of [blob], or null when its header is not that of a device list. */
    fun rootOf(blob: ByteArray): String? {
        if (blob.size < ROOT_OFFSET + 2 || !blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC) || blob[MAGIC.size].toInt() != FORMAT) return null
        val length = ByteBuffer.wrap(blob).getShort(ROOT_OFFSET).toInt() and 0xFFFF
        if (length == 0 || blob.size < ROOT_OFFSET + 2 + length) return null
        return String(blob, ROOT_OFFSET + 2, length, Charsets.UTF_8)
    }

    /** The device DIDs [blob] names, for a list the main device of this account signed; none when it is cut short. */
    fun devicesOf(blob: ByteArray): List<String> {
        if (rootOf(blob) == null) return emptyList()
        val buffer = ByteBuffer.wrap(blob, ROOT_OFFSET, blob.size - ROOT_OFFSET)
        return try {
            // The root, its length before it
            val root = buffer.getShort().toInt() and 0xFFFF
            buffer.position(buffer.position() + root)
            List(buffer.get().toInt() and 0xFF) {
                val did = ByteArray(buffer.getShort().toInt() and 0xFFFF).also { buffer.get(it) }
                buffer.position(buffer.position() + KEY_BYTES)
                String(did, Charsets.UTF_8)
            }
        } catch (e: java.nio.BufferUnderflowException) {
            emptyList()
        } catch (e: IllegalArgumentException) {
            emptyList()
        }
    }
}
