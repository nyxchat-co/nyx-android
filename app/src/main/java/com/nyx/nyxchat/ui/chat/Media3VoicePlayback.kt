package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.attachment.usecase.CloseAttachmentPlayerUseCase
import com.nyx.nyxchat.domain.attachment.usecase.OpenAttachmentPlayerParams
import com.nyx.nyxchat.domain.attachment.usecase.OpenAttachmentPlayerUseCase
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject

class Media3VoicePlayback @Inject constructor(
    private val openAttachmentPlayerUseCase: OpenAttachmentPlayerUseCase,
    private val closeAttachmentPlayerUseCase: CloseAttachmentPlayerUseCase,
) : VoicePlaybackFactory {
    override fun create(
        scope: CoroutineScope,
        onPlayback: (PlaybackUi?) -> Unit,
        onFailure: () -> Unit,
        storedSpeed: Float?,
        onSpeedChosen: (Float) -> Unit,
        onEnded: (attachmentId: String) -> Unit,
    ): VoicePlayback = AttachmentPlaybackController(
        scope = scope,
        openPlayer = { attachmentId, kind -> openAttachmentPlayerUseCase(OpenAttachmentPlayerParams(attachmentId, kind)) },
        closePlayer = { player -> closeAttachmentPlayerUseCase(player) },
        onPlayback = onPlayback,
        onFailure = onFailure,
        storedSpeed = storedSpeed,
        onSpeedChosen = onSpeedChosen,
        onEnded = onEnded,
    )
}
