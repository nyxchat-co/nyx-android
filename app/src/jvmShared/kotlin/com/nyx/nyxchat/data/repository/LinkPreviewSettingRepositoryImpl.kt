package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSettingRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The link preview switch in the same preferences file as the other attachment settings: one key
 * holding `true` or `false` as text. Anything else, or nothing, reads as the default, off, so a
 * damaged entry cannot switch on a page load the user never asked for.
 */
@Singleton
class LinkPreviewSettingRepositoryImpl @Inject constructor(
    private val preferences: AutoDownloadPreferences,
) : LinkPreviewSettingRepository {

    override fun isEnabled(): Boolean = preferences.getString(KEY)?.toBooleanStrictOrNull() ?: false

    override fun setEnabled(enabled: Boolean) = preferences.putString(KEY, enabled.toString())

    private companion object {
        const val KEY = "link_previews_enabled"
    }
}
