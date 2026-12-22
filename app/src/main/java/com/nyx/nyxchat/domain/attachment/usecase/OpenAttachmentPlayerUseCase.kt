package com.nyx.nyxchat.domain.attachment.usecase

import androidx.media3.common.Player
import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.repository.AttachmentPlaybackRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Parameters for opening a player.
 *
 * @property attachmentId the local id of the video or voice note, never its blob id
 * @property kind [AttachmentKind.VIDEO] or [AttachmentKind.VOICE]; it chooses the audio attributes
 */
data class OpenAttachmentPlayerParams(
    val attachmentId: String,
    val kind: AttachmentKind,
)

/**
 * Opens the player of a video or a voice note the user wants to hear or watch (`docs/protocols/attachments.md`, "On the device").
 * The player comes back unprepared: the screen prepares it, plays it, and closes it
 * through [CloseAttachmentPlayerUseCase] when it leaves. Main thread only.
 */
@Singleton
class OpenAttachmentPlayerUseCase @Inject constructor(
    private val playback: AttachmentPlaybackRepository,
) : SyncUseCase<OpenAttachmentPlayerParams, Player> {

    /**
     * @throws IllegalArgumentException when the kind is neither a video nor a voice note
     */
    override operator fun invoke(params: OpenAttachmentPlayerParams): Player = playback.openPlayer(params.attachmentId, params.kind)
}
