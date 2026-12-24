package com.nyx.nyxchat.domain.group

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** The times at which group frames that were queued for later are due: those that wait already, then each new one. */
fun interface GroupCatchUpSchedule {
    fun due(): Flow<Long>

    companion object {
        val None = GroupCatchUpSchedule { emptyFlow() }
    }
}
