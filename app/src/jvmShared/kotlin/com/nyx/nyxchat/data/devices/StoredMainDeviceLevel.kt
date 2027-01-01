package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.control.Revisions
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/** [MainDeviceLevel] in the preferences, which a sign-out and a wipe clear. */
@Singleton
class StoredMainDeviceLevel @Inject constructor(
    private val preferences: UserPreferences,
) : MainDeviceLevel {

    private val moved = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val moves: Flow<Unit> = moved

    override val level: PrivacyLevel?
        @Synchronized get() {
            val (told, raised) = held()
            return listOfNotNull(told?.level, raised?.standingOver(told)?.level).maxOrNull()
        }

    @Synchronized
    override fun remember(level: PrivacyLevel, rev: Long): Boolean {
        // One far ahead of the clock would outrank every level told after it
        if (!Revisions.isSound(rev, System.currentTimeMillis())) return false
        val (told, raised) = held()
        if (told != null && rev < told.rev) return false
        val before = this.level
        store(Entry(rev, level), raised)
        if (this.level != before) moved.tryEmit(Unit)
        return true
    }

    override var untaken: PrivacyLevel?
        @Synchronized get() {
            val stored = preferences.getString(KEY_UNTAKEN) ?: return null
            return PrivacyLevel.entries.firstOrNull { it.name == stored }
        }

        @Synchronized set(value) {
            if (value == null) preferences.removeValue(KEY_UNTAKEN) else preferences.saveString(KEY_UNTAKEN, value.name)
        }

    @Synchronized
    override fun raisedHere(level: PrivacyLevel, rev: Long) {
        val (told, raised) = held()
        if (raised != null && rev <= raised.rev) return
        store(told, Entry(rev, maxOf(level, raised?.standingOver(told)?.level ?: level)))
    }

    @Synchronized
    override fun forget() = preferences.removeValue(KEY)

    private data class Entry(val rev: Long, val level: PrivacyLevel) {
        /** Null once the main device told a level under a higher rev than this raise. */
        fun standingOver(told: Entry?): Entry? = takeIf { told == null || rev >= told.rev }
    }

    /** What was told and what was raised here, stored as one value so that they are written and forgotten together. */
    private fun held(): Pair<Entry?, Entry?> {
        val parts = preferences.getString(KEY)?.split(';') ?: return null to null
        return entry(parts.first()) to parts.getOrNull(1)?.let(::entry)
    }

    private fun entry(stored: String): Entry? {
        val rev = stored.substringBefore(' ').toLongOrNull() ?: return null
        val level = PrivacyLevel.entries.firstOrNull { it.name == stored.substringAfter(' ') } ?: return null
        // One stored past the ceiling counts as the oldest, so the next level told replaces it
        return Entry(Revisions.held(rev, System.currentTimeMillis()), level)
    }

    private fun store(told: Entry?, raised: Entry?) {
        preferences.saveString(KEY, told.text() + raised?.let { ";${it.text()}" }.orEmpty())
    }

    private fun Entry?.text(): String = this?.let { "${it.rev} ${it.level.name}" }.orEmpty()

    internal companion object {
        const val KEY = "main_device_privacy_level"
        const val KEY_UNTAKEN = "main_device_untaken_level"
    }
}
