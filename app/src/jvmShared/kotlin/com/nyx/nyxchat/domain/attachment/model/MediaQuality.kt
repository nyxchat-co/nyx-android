package com.nyx.nyxchat.domain.attachment.model

/**
 * How large and how finely the photos and videos the user sends are encoded (`docs/protocols/attachments.md`, "On the device").
 * Both levels re-encode every item and drop its metadata; neither ever sends the source's
 * own bytes. Whistle threads take [STANDARD] whatever is chosen.
 */
enum class MediaQuality {
    /** Photos to 2 560 px at JPEG quality 82, video to 1 280 px at up to 3 Mbit/s. */
    STANDARD,

    /** Photos to 3 840 px at JPEG quality 92, video to 1 920 px at up to 6 Mbit/s. */
    HD,

    ;

    companion object {
        val DEFAULT = STANDARD
    }
}
