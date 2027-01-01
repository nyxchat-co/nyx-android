package com.nyx.nyxchat.domain.group

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** What a long absence of a member of a group means for the frames sent and taken here (`docs/protocols/groups.md`, "A member who was away"). */
interface GroupCatchUpSchedule {
    /** The times at which group frames that were queued for later are due: those that wait already, then each new one. */
    fun due(): Flow<Long>

    /** A frame that waits until [at] was queued by somebody else: [due] brings that time too. */
    fun wakeAt(at: Long) {}

    /** Whether this device itself is back from an absence in which it may have missed frames. */
    fun isJustBack(): Boolean

    companion object {
        val None = object : GroupCatchUpSchedule {
            override fun due() = emptyFlow<Long>()

            override fun isJustBack() = false
        }
    }
}
