package com.nyx.nyxchat.domain.control

/**
 * How a contact was verified, as stored in `conversations.verified_via`. Every route gives the same
 * mark; the method is kept for the day it matters and is not shown.
 */
object VerifiedVia {
    /** First contact in person: the code was shown on a screen and read with the camera. */
    const val INVITE = "INVITE"

    /** A later in-person scan of the profile code, answered with a `contact-confirm`. */
    const val SCAN = "SCAN"

    /** A verification link opened from outside Nyx. */
    const val LINK = "LINK"

    /** The user compared the 60 digits. */
    const val DIGITS = "DIGITS"
}
