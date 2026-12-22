package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.attachment.repository.MediaQualityRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The media quality in the same preferences file as the other attachment settings: one key holding
 * the level's name. Nothing, or a name this build does not know, reads as [MediaQuality.DEFAULT],
 * so a damaged entry never raises the size of what is sent.
 */
@Singleton
class MediaQualityRepositoryImpl @Inject constructor(
    private val preferences: AutoDownloadPreferences,
) : MediaQualityRepository {

    override fun quality(): MediaQuality {
        val stored = preferences.getString(KEY)
        return MediaQuality.entries.firstOrNull { it.name == stored } ?: MediaQuality.DEFAULT
    }

    override fun setQuality(quality: MediaQuality) = preferences.putString(KEY, quality.name)

    private companion object {
        const val KEY = "media_quality"
    }
}
