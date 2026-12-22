package com.nyx.nyxchat.data.attachments.media.video

import com.nyx.nyxchat.data.attachments.media.VideoProbe
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FfmpegCommandsTest {
    @Test
    fun `the decode command names the timing option of the version`() {
        assertTrue("-fps_mode" in FfmpegCommands.decodeVideo(320, 240, 7 to 1))
        assertTrue("-fps_mode" in FfmpegCommands.decodeVideo(320, 240, null))
        assertTrue("-fps_mode" in FfmpegCommands.decodeVideo(320, 240, 5 to 1))
        val old = FfmpegCommands.decodeVideo(320, 240, 4 to 4)
        assertTrue("-vsync" in old)
        assertFalse("-fps_mode" in old)
        assertTrue("scale=320:240" in old)
    }

    @Test
    fun `the version of a first line is read, and a build from git has none`() {
        assertEquals(6 to 1, SystemFfmpeg.parseVersion("ffmpeg version 6.1.1-3ubuntu5 Copyright (c) 2000-2023"))
        assertEquals(7 to 1, SystemFfmpeg.parseVersion("ffmpeg version n7.1 Copyright"))
        assertEquals(null, SystemFfmpeg.parseVersion("ffmpeg version N-118000-gabcdef Copyright"))
    }

    @Test
    fun `the send command keeps every piece of the plan and drops the metadata`() {
        val command = FfmpegCommands.send(File("/in.mov"), File("/w/out.mp4"), 720, 1280, 2_000_000, "libx264")

        assertEquals(listOf("-vf", "scale=720:1280:flags=bicubic,format=yuv420p"), command.subList(command.indexOf("-vf"), command.indexOf("-vf") + 2))
        assertTrue(command.windowed(2).contains(listOf("-b:v", "2000000")))
        assertTrue(command.windowed(2).contains(listOf("-bufsize", "4000000")))
        assertTrue(command.windowed(2).contains(listOf("-map_metadata", "-1")))
        assertTrue(command.windowed(2).contains(listOf("-bsf:v", "filter_units=remove_types=6")))
        assertEquals("/w/out.mp4", command.last())
    }

    private fun probed(text: String) = (FfmpegCommands.parseProbe(text) as VideoProbeOutcome.Probed).video

    @Test
    fun `a probe answer gives the size, the clockwise turn and the length`() {
        assertEquals(VideoProbe(1920, 1080, 0, 12_345), probed("width=1920\nheight=1080\ncolor_transfer=bt709\nduration=N/A\nduration=12.345000\n"))
        assertEquals(90, probed("width=1080\nheight=1920\nduration=3.0\nrotation=-90.000000\nduration=3.0\n").rotationDegrees)
        assertEquals(270, probed("width=1080\nheight=1920\nduration=3.0\nrotation=90\nduration=3.0\n").rotationDegrees)
        assertEquals(180, probed("width=10\nheight=10\nrotation=180\nduration=1.0\n").rotationDegrees)
    }

    @Test
    fun `an unreadable, high dynamic range, slanted or too long video is refused`() {
        fun reason(text: String) = (FfmpegCommands.parseProbe(text) as VideoProbeOutcome.Refused).reason

        assertEquals(VideoRefusal.FAILED, reason(""))
        assertEquals(VideoRefusal.FAILED, reason("width=10\nheight=10\nduration=N/A\n"))
        assertEquals(VideoRefusal.FAILED, reason("width=10\nheight=10\ncolor_transfer=smpte2084\nduration=1.0\n"))
        assertEquals(VideoRefusal.FAILED, reason("width=10\nheight=10\ncolor_transfer=arib-std-b67\nduration=1.0\n"))
        assertEquals(VideoRefusal.FAILED, reason("width=10\nheight=10\nrotation=45\nduration=1.0\n"))
        assertEquals(VideoRefusal.TOO_LONG, reason("width=10\nheight=10\nduration=901.0\n"))
    }
}
