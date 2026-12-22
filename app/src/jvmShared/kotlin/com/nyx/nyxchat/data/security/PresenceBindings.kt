package com.nyx.nyxchat.data.security

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.security.PresenceClock
import com.nyx.nyxchat.domain.security.PresenceNow
import com.nyx.nyxchat.domain.security.PresenceState
import com.nyx.nyxchat.domain.security.PresenceStateStore
import javax.inject.Inject
import javax.inject.Singleton

/** [PresenceStateStore] in the encrypted preferences, which open before the PIN. */
@Singleton
class PreferencesPresenceStore
@Inject
constructor(
    private val preferences: UserPreferences,
) : PresenceStateStore {
    override fun current(): PresenceState? = preferences.currentPresenceState()

    override fun save(state: PresenceState, durable: Boolean): Boolean = preferences.setPresenceState(state, durable)
}

/** [PresenceClock] over the monotonic clock, its boot count and the wall clock. */
@Singleton
class SystemPresenceClock
@Inject
constructor(
    private val clock: MonotonicClock,
) : PresenceClock {
    override fun now(): PresenceNow = PresenceNow(clock.elapsedRealtimeMs(), clock.bootCount(), clock.wallClockMs())
}
