package com.nyx.nyxchat.ui.chat.components

/**
 * Opacities of the composer's attachment controls: the attach button, the selection chips and
 * the in-app camera's chrome; and the held mic's scale.
 *
 * Opacities, never colors — the hue always comes from `MaterialTheme.colorScheme`, so the controls
 * follow the theme instead of pinning white. The values match
 * [com.nyx.nyxchat.ui.settings.components.SettingsDefaults] so they read as the same glass the rest
 * of the app is made of.
 */
object AttachmentDefaults {
    /** The attach control while the peer's app has not confirmed it can receive attachments. */
    const val DISABLED_ALPHA = 0.38f

    /** Fill of a selection chip, one step brighter than a plain glass surface. */
    const val CHIP_ALPHA = 0.08f

    /** Fill of the chip whose "Send as file" row is open: two steps brighter, so the row reads as its. */
    const val CHIP_SELECTED_ALPHA = 0.16f

    /** The chip's glyph and label, and the hint under the composer. */
    const val SUPPORTING_ALPHA = 0.75f

    /** The camera's scrim behind its controls, so they read over any scene. */
    const val CAMERA_SCRIM_ALPHA = 0.4f

    /** How much the held mic grows while it records, so the finger still sees it is held. */
    const val VOICE_RECORDING_SCALE = 1.2f
}
