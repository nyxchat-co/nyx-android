package com.nyx.nyxchat.domain.attachment

/** The limits on what this build records and prepares (`docs/protocols/attachments.md`, "On the device"). */
object MediaLimits {

    /**
     * 15 minutes, the longest video sent: a longer one is refused before it
     * is transcoded, with "This video is too long (max 15 min)", and the in-app camera stops
     * recording before it.
     */
    const val MAX_VIDEO_DURATION_MS = 900_000L
}
