package com.nyx.nyxchat.data.attachments.media.video

/** What to tell a Linux user to type to get H.264 video support, from the distribution's `os-release`. */
object LinuxDistro {
    /** Systems whose root is read-only and updated as a whole: a package is not added with a command there. */
    private val IMAGE_BASED = setOf("silverblue", "kinoite", "sericea", "onyx", "coreos", "iot", "bazzite", "steamdeck")

    /**
     * The command that installs a system FFmpeg with H.264 for the distribution [osRelease] describes, matched on `ID` and the
     * words of `ID_LIKE`; null for one this does not know and for an image-based system, where the notice gives a general sentence.
     */
    fun installCommand(osRelease: String): String? {
        val fields = osRelease.lineSequence().mapNotNull { line ->
            val key = line.substringBefore('=', "").trim()
            if (key.isEmpty() || key.startsWith("#")) null else key to line.substringAfter('=').trim().trim('"', '\'')
        }.toMap()
        if (fields["VARIANT_ID"]?.lowercase() in IMAGE_BASED) return null
        val words = (listOfNotNull(fields["ID"]) + fields["ID_LIKE"].orEmpty().split(' ')).map { it.lowercase() }.filter { it.isNotEmpty() }
        return when {
            words.any { it == "debian" || it == "ubuntu" } -> "sudo apt install ffmpeg"
            words.any { it == "fedora" } -> "sudo dnf install ffmpeg-free openh264"
            words.any { it == "arch" } -> "sudo pacman -S ffmpeg"
            words.any { it.startsWith("opensuse") || it == "suse" } -> "sudo zypper install ffmpeg libopenh264-7"
            else -> null
        }
    }
}
