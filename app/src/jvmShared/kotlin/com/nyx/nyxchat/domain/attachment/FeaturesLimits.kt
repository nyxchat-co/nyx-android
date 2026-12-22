package com.nyx.nyxchat.domain.attachment

/** The limits of the capability record an organisation's accept carries (`docs/protocols/attachments.md`). */
object FeaturesLimits {

    /** The most capability names one `features` list holds. */
    const val MAX_NAMES = 32

    /** The longest capability name, in characters. */
    const val MAX_NAME_LENGTH = 32

    /** The largest `padded_size` any attachment has, whatever a peer's `max_bytes` says. */
    const val MAX_PADDED_SIZE = 104_857_600L
}
