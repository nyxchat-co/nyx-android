package com.nyx.nyxchat.ui.settings.components

/**
 * Alpha values that make up the Settings glass language.
 *
 * These are opacities, not colors — the hue always comes from
 * `MaterialTheme.colorScheme.onSurface`, so the surfaces follow the theme rather than pinning
 * white. Naming them here keeps the same magic floats from being retyped on every row, and
 * matches the alphas already used by `LanguageSelectionModal` and `BottomSheetModal` so the tab
 * sits in the app's existing visual language.
 */
object SettingsDefaults {
    /** Fill of a settings card / glass surface. */
    const val SURFACE_ALPHA = 0.05f

    /** Hairline border around a glass surface. */
    const val BORDER_ALPHA = 0.15f

    /** Divider between two rows inside the same card. */
    const val DIVIDER_ALPHA = 0.08f

    /** Primary row label. */
    const val LABEL_ALPHA = 1f

    /** Supporting text under a row label, and the current value on the right. */
    const val SUPPORTING_ALPHA = 0.6f

    /** Secondary text that still has to be readable — section headings, sheet body copy. */
    const val SECONDARY_ALPHA = 0.75f

    /** Trailing chevron and other decorative glyphs. */
    const val CHEVRON_ALPHA = 0.35f

    /** A row the user cannot act on right now. */
    const val DISABLED_ALPHA = 0.38f
}
