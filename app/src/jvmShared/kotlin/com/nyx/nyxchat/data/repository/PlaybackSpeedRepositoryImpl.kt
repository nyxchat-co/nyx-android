package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.domain.attachment.repository.PlaybackSpeedRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The voice-note speed in the same preferences file as the other attachment settings: one key
 * holding the float as text. A value that does not parse reads as never chosen, so a damaged
 * entry cannot stop a note from playing.
 */
@Singleton
class PlaybackSpeedRepositoryImpl @Inject constructor(
    private val preferences: AutoDownloadPreferences,
) : PlaybackSpeedRepository {

    override fun speed(): Float? = preferences.getString(KEY)?.toFloatOrNull()

    override fun setSpeed(speed: Float) = preferences.putString(KEY, speed.toString())

    private companion object {
        const val KEY = "voice_playback_speed"
    }
}
