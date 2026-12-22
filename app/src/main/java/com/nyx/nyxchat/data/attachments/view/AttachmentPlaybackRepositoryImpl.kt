package com.nyx.nyxchat.data.attachments.view

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.repository.AttachmentPlaybackRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The playback port over [AttachmentPlayerFactory] and the [AttachmentPlayers] registry
 * (`docs/protocols/attachments.md`, "On the device"): every player a screen opens is one the factory built over the item's
 * encrypted file and the registry holds, so the app lock releases it with the rest.
 */
@Singleton
class AttachmentPlaybackRepositoryImpl @Inject constructor(
    private val factory: AttachmentPlayerFactory,
    private val players: AttachmentPlayers,
) : AttachmentPlaybackRepository {

    override fun openPlayer(attachmentId: String, kind: AttachmentKind): Player = factory.create(attachmentId, kind)

    /**
     * Only the factory's ExoPlayers come through here; one of another type, which nothing builds,
     * is released directly so that it never leaks.
     */
    override fun closePlayer(player: Player) {
        when (player) {
            is ExoPlayer -> players.release(player)
            else -> player.release()
        }
    }
}
