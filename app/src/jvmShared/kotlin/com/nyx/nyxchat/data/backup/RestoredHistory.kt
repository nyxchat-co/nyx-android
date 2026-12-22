package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How far the history this device restored from an archive reaches: the time of the newest message
 * the archive held (epoch ms), `0` when it held none, and nothing on a device that never restored.
 *
 * A restore writes it once, and the ratchet sends it as the `have_until` of every `init {restored}`:
 * the peer resends what it sent after it. It is not read from the live messages, which move on
 * (a message sent or received after the restore is newer than the archive, and a peer told so
 * would never resend what the lost phone missed).
 */
interface RestoredHistory {
    fun get(): Long?

    fun set(newestMs: Long)

    fun clear()
}

@Singleton
class UserRestoredHistory @Inject constructor(
    private val preferences: UserPreferences,
) : RestoredHistory {
    override fun get(): Long? = preferences.getLong(KEY, ABSENT).takeIf { it != ABSENT }

    // saveLong commits synchronously.
    override fun set(newestMs: Long) = preferences.saveLong(KEY, newestMs)

    override fun clear() = preferences.removeValue(KEY)

    private companion object {
        const val KEY = "restored_have_until"
        const val ABSENT = -1L
    }
}
