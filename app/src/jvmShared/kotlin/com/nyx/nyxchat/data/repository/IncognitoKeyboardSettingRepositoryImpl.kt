package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.domain.keyboard.IncognitoKeyboardSettingRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The incognito keyboard switch in the same preferences file as the link preview one: one key
 * holding `true` or `false` as text. Anything else, or nothing, reads as the default, off.
 */
@Singleton
class IncognitoKeyboardSettingRepositoryImpl @Inject constructor(
    private val preferences: AutoDownloadPreferences,
) : IncognitoKeyboardSettingRepository {

    override fun isEnabled(): Boolean = preferences.getString(KEY)?.toBooleanStrictOrNull() ?: false

    override fun setEnabled(enabled: Boolean) = preferences.putString(KEY, enabled.toString())

    private companion object {
        const val KEY = "incognito_keyboard_enabled"
    }
}
