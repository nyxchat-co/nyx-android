package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.decode.DecodeChildLauncher
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import com.nyx.nyxchat.data.attachments.media.video.ChildMediaDecodeSession
import com.nyx.nyxchat.data.attachments.media.video.LinuxVideo
import com.nyx.nyxchat.data.attachments.media.video.MediaDecodeSession
import com.nyx.nyxchat.domain.attachment.model.VideoSupport
import com.nyx.nyxchat.data.storage.AppDirs
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The video seams of the viewer on this system: the decoder that runs outside this process. On macOS it is VideoToolbox and AudioToolbox in a child
 * of [decodeDir] in the sandbox of the image decoder, which may also open the one IOKit class that decoding pictures needs; no peer's byte reaches
 * a system codec in this process. On Linux it is the system's own `ffmpeg` ([LinuxVideo]), and nothing is bundled.
 */
@Singleton
class DesktopVideo(private val os: String, private val decodeDir: File) {
    @Inject constructor(dirs: AppDirs) : this(System.getProperty("os.name"), File(dirs.cache, "decode"))

    /** The folder beside the decode folder where the children that send a video keep what they write. */
    val workRoot: File get() = decodeDir.parentFile

    /** Whether this is macOS, whose children are started by [startTranscodeChild]; Linux and Windows have [probe] and [startTranscode]. */
    val mac = os.startsWith("Mac")
    private val linux = os.startsWith("Linux")
    private val windows = os.startsWith("Windows")
    private val linuxVideo by lazy { LinuxVideo(decodeDir) }
    private val windowsVideo by lazy { WindowsVideo(os, decodeDir) }
    private val launcher by lazy { DecodeChildLauncher(decodeDir, os, VIDEO_DECODE_MAIN, listOf(AUDIO_COMPONENT_SERVICE), listOf(IOSURFACE_CLASS)) }

    /** What this system can do with a video; on Linux it tries the codecs, so it is not for the main thread. */
    fun support(): VideoSupport = when {
        mac -> if (launcher.tier == DecodeChildLauncher.Tier.MAC_SANDBOX) VideoSupport(canPlay = true, canSend = true, gap = null) else VideoSupport(canPlay = false, canSend = false, gap = VideoSupport.Gap.NO_DECODER)
        linux -> linuxVideo.support()
        windows -> windowsVideo.support()
        else -> VideoSupport(canPlay = false, canSend = false, gap = VideoSupport.Gap.NO_DECODER)
    }

    /** Looks again, as the notice's "Check again" asks. */
    fun recheck() {
        VideoSupport.set(support())
    }

    /** Reads [source] where [mac] is false. */
    fun probe(source: File): VideoProbeOutcome = when {
        linux -> linuxVideo.probe(source)
        windows -> windowsVideo.probe(source)
        else -> VideoProbeOutcome.Refused(VideoRefusal.FAILED)
    }

    /**
     * Starts the transcode of [source] into `out.mp4` of [work] where [mac] is false. Linux is given the size as shown, which `ffmpeg` turns
     * the picture to; Windows the coded size, and keeps the turn in the header of the file.
     */
    fun startTranscode(source: File, work: File, shownWidth: Int, shownHeight: Int, codedWidth: Int, codedHeight: Int, bitRate: Int): Process = when {
        linux -> linuxVideo.startTranscode(source, work, shownWidth, shownHeight, bitRate)
        windows -> windowsVideo.startTranscode(source, work, codedWidth, codedHeight, bitRate)
        else -> throw IOException("This system cannot send a video")
    }

    /** Starts the child that reads or sends a video, in [workDir], where it may write, and with [source] to read; [arguments] follow its main class. */
    fun startTranscodeChild(workDir: File, source: File?, vararg arguments: String): Process {
        if (!mac) throw IOException("This system cannot send a video")
        val launcher = DecodeChildLauncher(workDir, os, TRANSCODE_MAIN, listOf(AUDIO_COMPONENT_SERVICE, LAUNCH_SERVICES_DATABASE), listOf(IOSURFACE_CLASS))
        return launcher.start(listOfNotNull(source), *arguments)
    }

    /** A fresh decoder for one video; throws [IOException] where the system has none. */
    fun newSession(): MediaDecodeSession {
        if (linux) return linuxVideo.newSession()
        if (windows) return windowsVideo.newSession()
        if (!mac) throw IOException("This system has no video decoder")
        return ChildMediaDecodeSession(launcher::start)
    }

    private companion object {
        const val VIDEO_DECODE_MAIN = "com.nyx.nyxchat.desktop.media.VideoDecodeChildMainKt"
        const val TRANSCODE_MAIN = "com.nyx.nyxchat.desktop.media.AvFoundationTranscodeMainKt"

        /** The service AVFoundation asks for to find the types of a file it opens. */
        const val LAUNCH_SERVICES_DATABASE = "com.apple.lsd.mapdb"

        /** The service AudioToolbox asks for to find its AAC decoder. */
        const val AUDIO_COMPONENT_SERVICE = "com.apple.audio.AudioComponentRegistrar"

        /** The one IOKit class VideoToolbox's decoder needs to hand pictures over in shared surfaces. */
        const val IOSURFACE_CLASS = "IOSurfaceRootUserClient"
    }
}
