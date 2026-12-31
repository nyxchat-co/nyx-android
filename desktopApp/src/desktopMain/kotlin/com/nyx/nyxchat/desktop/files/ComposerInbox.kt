package com.nyx.nyxchat.desktop.files

import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow

/**
 * Where drops and pastes leave what they brought. Only an open chat takes them: the composer of the chat on screen collects
 * [incoming], and what arrives while none does is discarded with a notice, never kept for the next chat that opens. What a chat
 * was handed and had not yet attached goes when the chat closes.
 */
@Singleton
class ComposerInbox(private val inApp: InAppNotifier, private val ownExports: File) {
    @Inject constructor(inApp: InAppNotifier, dirs: AppDirs) : this(inApp, DesktopAttachmentDrag.folder(dirs))

    private val open = AtomicReference<Channel<List<IncomingMedia>>?>(null)

    private val dragged = MutableStateFlow(false)

    /** Files or a picture are being dragged over the window. */
    val dragOver: StateFlow<Boolean> = dragged
    fun onDragOver(over: Boolean) {
        dragged.value = over
    }

    /** What is dropped or pasted while the collecting chat is open; the chat is open for as long as it collects. */
    fun incoming(): Flow<List<IncomingMedia>> = flow {
        val channel = Channel<List<IncomingMedia>>(Channel.BUFFERED)
        open.set(channel)
        try {
            for (batch in channel) emit(batch)
        } finally {
            open.compareAndSet(channel, null)
            channel.cancel()
        }
    }

    /** What is dropped back from a drag of ours is dropped: those files are decrypted copies that the next drag deletes. */
    fun offer(dropped: List<IncomingMedia>) {
        val media = dropped.filterNot { it is IncomingMedia.FromFile && it.file.canonicalFile.startsWith(ownExports.canonicalFile) }
        if (media.isEmpty()) return
        val chat = open.get()
        if (chat == null || chat.trySend(media).isFailure) inApp.error(R.string.desktop_drop_without_chat)
    }
}
