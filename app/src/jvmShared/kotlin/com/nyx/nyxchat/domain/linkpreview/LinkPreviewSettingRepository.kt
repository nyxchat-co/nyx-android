package com.nyx.nyxchat.domain.linkpreview

/**
 * Whether this phone loads the pages the user links, to build their previews. One setting for the
 * whole app, off by default. It governs sending only: a preview that arrives is shown either way.
 *
 * Synchronous on purpose, as the other preference-backed settings are: a single flag already in
 * memory, read when a draft is checked and written from a tap.
 */
interface LinkPreviewSettingRepository {
    /** Whether previews are built; false until the user turns them on. */
    fun isEnabled(): Boolean

    fun setEnabled(enabled: Boolean)
}
