package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.decode.DecodeChildLauncher
import com.nyx.nyxchat.data.attachments.media.DesktopVoiceEncoder
import com.nyx.nyxchat.data.attachments.media.FfmpegTool
import com.nyx.nyxchat.data.attachments.media.FfmpegUnavailableException
import com.nyx.nyxchat.data.attachments.media.FfmpegVoiceNoteDecoder
import com.nyx.nyxchat.data.attachments.media.VoiceAudioSource
import com.nyx.nyxchat.data.attachments.media.VoiceEncoder
import com.nyx.nyxchat.data.attachments.media.VoiceNoteDecoder
import com.nyx.nyxchat.data.storage.AppDirs
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The voice seams of the composer and the bubble on this system: AudioToolbox on macOS, Media Foundation on Windows and
 * the LGPL FFmpeg that ships with the app on Linux, never FFmpeg on the other two. The microphone records at 16 kHz
 * where the line takes it and at 44.1 kHz otherwise, and at 44.1 kHz only on Windows, whose AAC encoder takes no 16 kHz. A peer's
 * note is decoded in a child process of [decodeDir] on macOS and Windows, and by the FFmpeg process on Linux, never in this one.
 * On Linux FFmpeg runs in the isolation of the decode child, which leaves it no network, no home and nothing to write.
 */
@Singleton
class DesktopVoice(private val os: String, private val decodeDir: File) {
    @Inject constructor(dirs: AppDirs) : this(System.getProperty("os.name"), File(dirs.cache, "decode"))

    private val mac = os.startsWith("Mac")
    private val windows = os.startsWith("Windows")
    private val launcher by lazy { DecodeChildLauncher(decodeDir, os, VOICE_DECODE_MAIN, listOf(AUDIO_COMPONENT_SERVICE)) }
    private val childDecoder by lazy { ChildVoiceNoteDecoder(launcher::start) }

    /** A fresh encoder for one recording. */
    fun newEncoder(): VoiceEncoder = when {
        mac -> CoreAudioVoiceEncoder()
        windows -> MediaFoundationVoiceEncoder()
        else -> DesktopVoiceEncoder(linuxFfmpeg())
    }

    val decoder: VoiceNoteDecoder
        get() = when {
            mac || windows -> childDecoder
            else -> FfmpegVoiceNoteDecoder(linuxFfmpeg())
        }

    /** The microphone, or null when no input line opens. */
    fun openSource(): VoiceAudioSource? = DesktopVoiceAudioSource.open(if (windows) intArrayOf(44_100) else intArrayOf(16_000, 44_100))

    fun newPlayer(): VoiceNotePlayer = VoiceNotePlayer(decoder)

    private fun linuxFfmpeg(): FfmpegTool = FfmpegTool.bundled(launcher::isolate) ?: throw FfmpegUnavailableException("This build has no FFmpeg for this system")

    private companion object {
        const val VOICE_DECODE_MAIN = "com.nyx.nyxchat.desktop.media.VoiceDecodeChildMainKt"

        /** The one service AudioToolbox asks for to find its AAC decoder. */
        const val AUDIO_COMPONENT_SERVICE = "com.apple.audio.AudioComponentRegistrar"
    }
}
