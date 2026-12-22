package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.gcall.GroupCallController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** Ends the calls before the app locks or quits, so the peer gets the end and not a silence. */
@Singleton
class CallHangup internal constructor(
    private val engaged: Flow<Boolean>,
    private val hangUp: suspend () -> Unit,
) {
    @Inject
    constructor(calls: CallController, groupCalls: GroupCallController) : this(
        engaged = combine(calls.state, groupCalls.state) { call, group -> call.holdsSession || group.isEngaged },
        hangUp = {
            if (groupCalls.state.value.isEngaged) groupCalls.hangUp()
            if (calls.state.value.holdsSession) calls.handle(CallEvent.HangUp)
        },
    )

    /** Hangs up what is engaged and waits up to [waitMs] for the end to go out. */
    suspend fun endAll(waitMs: Long = END_WAIT_MS) {
        if (!engaged.first()) return
        hangUp()
        withTimeoutOrNull(waitMs) { engaged.first { !it } }
    }

    private companion object {
        const val END_WAIT_MS = 2_000L
    }
}
