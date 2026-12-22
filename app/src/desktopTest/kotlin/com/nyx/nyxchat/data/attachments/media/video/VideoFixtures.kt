package com.nyx.nyxchat.data.attachments.media.video

import java.nio.ByteBuffer

/** The small videos under `resources/video`, made once with VideoToolbox's encoders: 320 x 240, 2 s, 25 fps. */
object VideoFixtures {
    fun bytes(name: String): ByteArray = checkNotNull(VideoFixtures::class.java.getResourceAsStream("/video/$name")) { name }.use { it.readBytes() }

    fun movie(name: String): Mp4Video = Mp4VideoReader.read(RandomBytes.of(bytes(name)))

    /** Where the box of [type] starts, searching [bytes] from [from]; the first four bytes of a box are its size. */
    fun find(bytes: ByteArray, type: String, from: Int = 0): Int {
        val needle = type.toByteArray(Charsets.ISO_8859_1)
        for (at in from + 4 until bytes.size - 4) if (needle.indices.all { bytes[at + it] == needle[it] }) return at - 4
        error("no $type")
    }

    fun putInt(bytes: ByteArray, at: Int, value: Int) {
        ByteBuffer.wrap(bytes).putInt(at, value)
    }

    fun getInt(bytes: ByteArray, at: Int): Int = ByteBuffer.wrap(bytes).getInt(at)
}
