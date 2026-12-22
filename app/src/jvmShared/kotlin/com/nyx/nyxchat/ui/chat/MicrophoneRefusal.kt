package com.nyx.nyxchat.ui.chat

/**
 * Why the composer shows the microphone's reason (`docs/protocols/attachments.md`, "On the device"), and so what its
 * action does.
 */
internal enum class MicrophoneRefusal {
    /** Refused, and Android will ask again: the action asks. */
    ASK_AGAIN,

    /**
     * Refused for good (a second refusal on Android 11 and later, or "Don't ask again"): a request
     * comes back refused without a dialog, so the action opens Nyx's settings instead.
     */
    OPEN_SETTINGS,
}

/**
 * What a request for the microphone came to: nothing to show once [granted]; otherwise, by
 * [canAskAgain] (`shouldShowRequestPermissionRationale` right after the refusal), whether the
 * action asks again or opens the settings.
 */
internal fun microphoneRefusalOf(granted: Boolean, canAskAgain: Boolean): MicrophoneRefusal? = when {
    granted -> null
    canAskAgain -> MicrophoneRefusal.ASK_AGAIN
    else -> MicrophoneRefusal.OPEN_SETTINGS
}

/**
 * Sends the user to Android's details screen for Nyx, where its permissions are.
 *
 * @return false when it did not resolve.
 */
