package com.nyx.nyxchat.domain.devices

import kotlin.random.Random

/**
 * The version of a signed device list (protocol 7.6). A root starts at a random version in [1, 2^24] and
 * steps by a random amount in [1, 2^16], drawn per root, so two contacts cannot match version numbers.
 */
object ListVersions {

    private const val FIRST_MAX = 1L shl 24
    private const val STEP_MAX = 1L shl 16
    private const val LIMIT = 0xFFFF_FFFFL

    /** The version after [last] (null for a root that has none yet), or null when the next one would not fit in 32 bits. */
    fun next(last: Long?, random: Random = Random.Default): Long? {
        if (last == null) return random.nextLong(1, FIRST_MAX + 1)
        return (last + random.nextLong(1, STEP_MAX + 1)).takeIf { it <= LIMIT }
    }

    /** The version a blob names, read from its fixed header: `NYXD`, format, then `u32 version`. */
    fun of(blob: ByteArray): Long? {
        if (blob.size < HEADER) return null
        return java.nio.ByteBuffer.wrap(blob).getInt(OFFSET).toLong() and LIMIT
    }

    private const val OFFSET = 5
    private const val HEADER = OFFSET + 4
}

/** What can be read of a signed device list without checking its signature: only for a list that the main device of this very account sent over a link pair. */
object ListBlob {

    private const val ROOT_OFFSET = 4 + 1 + 4
    private const val IK_BYTES = 32

    /** The device DIDs [blob] names, or none when it is cut short. */
    fun devicesOf(blob: ByteArray): List<String> {
        val buffer = java.nio.ByteBuffer.wrap(blob)
        if (blob.size < ROOT_OFFSET + 2) return emptyList()
        var at = ROOT_OFFSET + 2 + (buffer.getShort(ROOT_OFFSET).toInt() and 0xFFFF)
        if (at >= blob.size) return emptyList()
        val count = blob[at++].toInt() and 0xFF
        val dids = ArrayList<String>()
        repeat(count) {
            if (at + 2 > blob.size) return emptyList()
            val length = buffer.getShort(at).toInt() and 0xFFFF
            at += 2
            if (at + length + IK_BYTES > blob.size) return emptyList()
            dids += String(blob, at, length, Charsets.UTF_8)
            at += length + IK_BYTES
        }
        return dids
    }
}
