package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The `restore_pending` flag: set, synchronously, before a restore writes anything, and cleared
 * once setup has completed or everything written was undone. A flag still set at the next start
 * means a restore was interrupted, and its leftovers are wiped before anything else runs.
 */
interface RestoreMarker {
    fun isPending(): Boolean

    fun set()

    fun clear()
}

@Singleton
class UserRestoreMarker @Inject constructor(
    private val preferences: UserPreferences,
) : RestoreMarker {
    override fun isPending(): Boolean = preferences.getLong(KEY, 0L) != 0L

    // saveLong commits synchronously.
    override fun set() = preferences.saveLong(KEY, 1L)

    override fun clear() = preferences.saveLong(KEY, 0L)

    private companion object {
        const val KEY = "restore_pending"
    }
}
