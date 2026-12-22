package com.nyx.nyxchat.data.attachments.media.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinuxDistroTest {
    private val apt = "sudo apt install ffmpeg"
    private val dnf = "sudo dnf install ffmpeg-free openh264"
    private val pacman = "sudo pacman -S ffmpeg"
    private val zypper = "sudo zypper install ffmpeg libopenh264-7"

    @Test
    fun `each family of distribution gets its own command`() {
        val table = listOf(
            "ID=ubuntu\nID_LIKE=debian" to apt,
            "ID=linuxmint\nID_LIKE=\"ubuntu debian\"" to apt,
            "ID=debian" to apt,
            "ID=\"fedora\"\nVARIANT_ID=workstation" to dnf,
            "ID=rocky\nID_LIKE=\"rhel centos fedora\"" to dnf,
            "ID=arch" to pacman,
            "ID=manjaro\nID_LIKE=arch" to pacman,
            "ID=opensuse-tumbleweed\nID_LIKE=\"opensuse suse\"" to zypper,
            "ID=\"opensuse-leap\"\nID_LIKE=\"suse opensuse\"" to zypper,
        )
        for ((osRelease, command) in table) assertEquals(osRelease, command, LinuxDistro.installCommand(osRelease))
    }

    @Test
    fun `an image-based or unknown system gets no command`() {
        assertNull(LinuxDistro.installCommand("ID=fedora\nVARIANT_ID=silverblue"))
        assertNull(LinuxDistro.installCommand("ID=nixos"))
        assertNull(LinuxDistro.installCommand(""))
    }
}
