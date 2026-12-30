package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Looks at the room of a call that a member other than its starter says is over (`docs/protocols/group-calls.md`, "Group frames"): the
 * call stays while someone is in it. A leaver may still be counted, so a room with someone in it is looked at again
 * [AGAIN_MS] later. An empty, missing or unknown room is over.
 */
@Singleton
class GroupCallEndCheck @Inject constructor(
    private val controller: Lazy<GroupCallController>,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val running = ConcurrentHashMap<String, Job>()

    /** The calls whose room was not seen with someone in it yet. */
    private val undecided = ConcurrentHashMap.newKeySet<String>()

    /** Runs [end] once [call] is found to be over. One check per call runs at a time, and joining the call stops it. */
    fun start(call: GroupCall, end: suspend () -> Unit) {
        val check = scope.launch(start = CoroutineStart.LAZY) {
            val check = coroutineContext[Job]
            val joined = launch {
                controller.get().state.first { it.isEngaged && it.callId == call.callId }
                check?.cancel()
            }
            try {
                if (!isOn(call)) end()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The end of a group call was not taken (${e.javaClass.simpleName})")
            }
            joined.cancel()
        }
        if (running.putIfAbsent(call.callId, check) != null) {
            check.cancel()
            return
        }
        undecided += call.callId
        check.invokeOnCompletion {
            undecided -= call.callId
            running.remove(call.callId, check)
        }
        check.start()
    }

    /** Whether [callId] was said to be over and its room has not answered yet, or answered so and the end is being written down. */
    fun isUndecided(callId: String): Boolean = callId in undecided

    private suspend fun isOn(call: GroupCall): Boolean {
        if (!hasSomeone(call)) return false
        undecided -= call.callId
        delay(AGAIN_MS)
        return hasSomeone(call)
    }

    private suspend fun hasSomeone(call: GroupCall): Boolean = (controller.get().peekOnce(call).count ?: 0) > 0

    private companion object {
        const val TAG = "GCALL_FLOW"

        /** How long the mediator keeps a room's count. */
        const val COUNT_KEPT_MS = 10_000L

        /** Past [COUNT_KEPT_MS], so the second look is answered with a new count. */
        const val AGAIN_MS = COUNT_KEPT_MS + 1_000L
    }
}
