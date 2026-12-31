package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.security.MonotonicClock
import com.nyx.nyxchat.domain.devices.JoinMarker
import com.nyx.nyxchat.domain.devices.JoinStage
import com.nyx.nyxchat.domain.devices.LinkClock
import javax.inject.Inject
import javax.inject.Singleton

/** [JoinMarker] in the preferences, which open before the PIN. */
@Singleton
class PreferenceJoinMarker @Inject constructor(private val preferences: UserPreferences) : JoinMarker {

    override fun stage(): JoinStage? {
        val stored = preferences.getString(KEY)
        return JoinStage.entries.firstOrNull { it.name == stored }
    }

    override fun mark(stage: JoinStage): Boolean = preferences.commitString(KEY, stage.name)

    override fun clear(): Boolean = preferences.getString(KEY) == null || preferences.commitString(KEY, null)

    private companion object {
        const val KEY = "join_pending"
    }
}

@Singleton
class MonotonicLinkClock @Inject constructor(private val clock: MonotonicClock) : LinkClock {
    override fun elapsedMs(): Long = clock.elapsedRealtimeMs()
}
