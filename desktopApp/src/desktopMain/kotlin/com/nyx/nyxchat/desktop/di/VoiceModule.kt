package com.nyx.nyxchat.desktop.di

import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.media.DesktopVoiceMp4Writer
import com.nyx.nyxchat.data.attachments.media.VoiceRecorder
import com.nyx.nyxchat.desktop.media.DesktopVoice
import com.nyx.nyxchat.di.IoDispatcher
import dagger.Module
import dagger.Provides
import kotlinx.coroutines.CoroutineDispatcher
import javax.inject.Singleton

/** The recorder of voice notes over the microphone, the OS AAC codec and an MP4 writer that holds the file in memory until it is whole. */
@Module
object VoiceModule {
    @Provides
    @Singleton
    fun voiceRecorder(voice: DesktopVoice, files: AttachmentFileStore, @IoDispatcher ioDispatcher: CoroutineDispatcher): VoiceRecorder = VoiceRecorder(
        openSource = voice::openSource,
        newEncoder = voice::newEncoder,
        newTmpFile = files::newTmpFile,
        newWriter = { file, sampleRate -> DesktopVoiceMp4Writer(file.outputStream(), sampleRate) },
        dispatcher = ioDispatcher,
    )
}
