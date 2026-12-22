package com.nyx.nyxchat.ui.hidden

/** Why the two entries of a new secret code were not saved. The screen shows its own localized copy. */
enum class SecretCodeError {
    /** Not four to eight digits. */
    INVALID,

    /** The second entry differs from the first. */
    MISMATCH,

    /** The code could not be written. */
    FAILED,

    /** The code could not be removed. */
    REMOVE_FAILED,
}
