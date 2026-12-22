package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.repository.DefaultChatTimerRepository
import javax.inject.Inject
import javax.inject.Singleton

/** The default timer in the same preferences file as the other chat settings: one key holding the seconds as text. */
@Singleton
class DefaultChatTimerRepositoryImpl @Inject constructor(
    private val preferences: AutoDownloadPreferences,
) : DefaultChatTimerRepository {

    override fun secs(): Int = preferences.getString(KEY)?.toIntOrNull()?.takeIf { it in ChatTimerCodec.CHOICES } ?: 0

    override fun setSecs(secs: Int) = preferences.putString(KEY, secs.toString())

    private companion object {
        const val KEY = "default_chat_timer_secs"
    }
}
