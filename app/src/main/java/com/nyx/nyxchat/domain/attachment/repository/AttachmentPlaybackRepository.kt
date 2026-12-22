package com.nyx.nyxchat.domain.attachment.repository

import androidx.media3.common.Player
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind

/**
 * The players of this device's video and voice attachments (`docs/protocols/attachments.md`, "On the device"): the data
 * layer builds each one over the item's encrypted file, decrypting as it plays, and holds it until
 * it is closed here or released by the app lock.
 *
 * The player is Media3's [Player] and nothing more: no media session, no metadata, so nothing
 * about a voice note or a video reaches the lock screen or a car over Bluetooth. A screen prepares
 * and drives the player it opens, attaches its own secure surface for a video, and closes it when
 * it leaves. Both calls run on the main thread, whose looper the player uses.
 */
interface AttachmentPlaybackRepository {

    /**
     * A player of the item [attachmentId], a video or a voice note, with its media item set and
     * not prepared yet. It reads the item's file only, a video while it is still downloading
     * included; a voice note plays once it is whole.
     *
     * @throws IllegalArgumentException when [kind] is neither [AttachmentKind.VIDEO] nor
     *   [AttachmentKind.VOICE]
     */
    fun openPlayer(attachmentId: String, kind: AttachmentKind): Player

    /**
     * Releases [player], one [openPlayer] built, and forgets it. A player the app lock already
     * released is left alone.
     */
    fun closePlayer(player: Player)
}
