package com.nyx.nyxchat.domain.control

/**
 * How the scanner got the invite code it answered, as stored in `conversations.scan_intake` of its
 * PENDING row. Only [CAMERA] can verify a contact: a code that arrived as a link has been
 * through some channel, and nothing says who else saw it. A link is [LINK] however it was opened, so
 * a tap inside a Nyx chat counts the same as one from outside.
 */
object ScanIntake {
    /** The code was read off the other phone's screen with this device's camera. */
    const val CAMERA = "CAMERA"

    /** An invite link, opened from outside Nyx or inside it. */
    const val LINK = "LINK"

    /** A one-time word code, typed or pasted: it can never verify a contact. */
    const val CODE = "CODE"
}
