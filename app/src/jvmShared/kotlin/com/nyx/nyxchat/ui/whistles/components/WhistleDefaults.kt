package com.nyx.nyxchat.ui.whistles.components

/**
 * Opacities that make up the Whistles surfaces.
 *
 * These are alphas, not colors — the hue always comes from `MaterialTheme.colorScheme`, so the
 * directory, the organisation detail and the whistle banners follow the theme rather than pinning
 * white. Every name shared with `SettingsDefaults` carries the same value, so the two features
 * read as one visual language; [PROGRESS_ALPHA] names the app-wide loading alpha, which Settings
 * has no use for.
 */
object WhistleDefaults {
    /** Fill of a glass card: a directory row, the anonymity notice, the message field wrapper. */
    const val SURFACE_ALPHA = 0.05f

    /** Hairline border around a glass surface. */
    const val BORDER_ALPHA = 0.15f

    /** Primary label: organisation name, section heading. */
    const val LABEL_ALPHA = 1f

    /** Supporting copy: description, response-time hint, character counter. */
    const val SUPPORTING_ALPHA = 0.6f

    /** Secondary text that still has to read comfortably — body copy, notice paragraphs. */
    const val SECONDARY_ALPHA = 0.75f

    /**
     * An organisation that is not accepting whistles. Above the Material 0.38 disabled value on
     * purpose: the row is still readable and still tappable, it just cannot be written to.
     */
    const val INACTIVE_ALPHA = 0.45f

    /** The neutral banner's wash of the content colour: a quiet strip, as a selected row is. */
    const val NEUTRAL_BANNER_ALPHA = 0.08f

    /** Wash behind a status chip on a whistle row. */
    const val STATUS_CHIP_ALPHA = 0.18f

    /** Scrim behind a confirmation dialog, matching the delete confirmation's rgba(9,12,16,0.5). */
    const val SCRIM_ALPHA = 0.5f

    /**
     * Loading spinner and loading placeholder. This is the app-wide 0.7 the chat and group
     * screens also draw their spinners at, named here for the Whistles tab rather than a
     * Whistles-only value.
     */
    const val PROGRESS_ALPHA = 0.7f
}
