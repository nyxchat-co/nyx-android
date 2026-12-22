package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.domain.attachment.WhistleVoiceWarningRepository
import javax.inject.Inject
import javax.inject.Singleton

/** The warning's "seen" flag in the same preferences file as the other switches; not sensitive, so one plain `true`. */
@Singleton
class WhistleVoiceWarningRepositoryImpl @Inject constructor(
    private val preferences: AutoDownloadPreferences,
) : WhistleVoiceWarningRepository {

    override fun isSeen(): Boolean = preferences.getString(KEY)?.toBooleanStrictOrNull() ?: false

    override fun markSeen() = preferences.putString(KEY, true.toString())

    private companion object {
        const val KEY = "whistle_voice_warning_seen"
    }
}
