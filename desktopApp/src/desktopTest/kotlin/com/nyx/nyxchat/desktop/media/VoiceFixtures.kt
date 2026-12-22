package com.nyx.nyxchat.desktop.media

/** The voice fixtures of `src/desktopTest/resources/voice`: 2 s of a 440 Hz tone at 16 kHz mono, AAC-LC at 32 kbit/s. */
internal object VoiceFixtures {
    fun resource(path: String): ByteArray = (VoiceFixtures::class.java.getResourceAsStream("/$path") ?: error("Missing fixture $path")).use { it.readBytes() }

    /** The access units of an ADTS stream: every frame without its seven byte header. */
    fun accessUnits(adts: ByteArray): List<List<Byte>> {
        val units = mutableListOf<List<Byte>>()
        var at = 0
        while (at < adts.size) {
            val length = ((adts[at + 3].toInt() and 3) shl 11) or ((adts[at + 4].toInt() and 0xFF) shl 3) or ((adts[at + 5].toInt() and 0xFF) shr 5)
            units += adts.copyOfRange(at + 7, at + length).toList()
            at += length
        }
        return units
    }
}
