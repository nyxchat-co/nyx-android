package com.nyx.nyxchat.domain.attachment.usecase

import androidx.media3.common.Player
import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.attachment.repository.AttachmentPlaybackRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Closes a player [OpenAttachmentPlayerUseCase] opened, once its screen is done with it
 * (`docs/protocols/attachments.md`, "On the device"): the player is released and forgotten. One the app lock already
 * released is left alone. Main thread only.
 */
@Singleton
class CloseAttachmentPlayerUseCase @Inject constructor(
    private val playback: AttachmentPlaybackRepository,
) : SyncUseCase<Player, Unit> {

    override operator fun invoke(params: Player) = playback.closePlayer(params)
}
