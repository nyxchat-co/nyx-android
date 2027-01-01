package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.auth.EngagedCallHook
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Whether a call holds the session open past the app lock (`docs/protocols/calls.md`, "On the device"). Cheap, so the lock can read it before any call exists. */
@Singleton
class CallEngagement @Inject constructor() : EngagedCallHook {
    private val oneToOne = MutableStateFlow(false)
    private val group = MutableStateFlow(false)
    private val engaged = MutableStateFlow(false)
    private val holding = MutableStateFlow(false)
    override val isCallEngaged: StateFlow<Boolean> = engaged.asStateFlow()
    override val holdsSession: StateFlow<Boolean> = holding.asStateFlow()

    /** A group call began, and what its end leaves to do is not done yet. */
    private var groupUnfinished = false

    /** Words of a ring that are on their way to our other devices. */
    private var words = 0

    /** A group call holds the device; a 1:1 call neither rings nor starts meanwhile. */
    val groupEngaged: Boolean get() = group.value

    /** A 1:1 call holds the device; a group call cannot start meanwhile. */
    val oneToOneEngaged: Boolean get() = oneToOne.value

    /** The ring of a push rings here and no offer was read for it yet. Read on every push, before any key is there. */
    @Volatile
    var genericRing: Boolean = false
        internal set

    @Synchronized
    internal fun set(value: Boolean) {
        oneToOne.value = value
        publish()
    }

    /** The device is free the moment the call ends; the session is held until [groupFinished]. */
    @Synchronized
    fun setGroup(value: Boolean) {
        if (value) groupUnfinished = true
        group.value = value
        publish()
    }

    /** The room of the group call that ended is closed and its end was sent or stays queued. */
    @Synchronized
    fun groupFinished() {
        groupUnfinished = false
        publish()
    }

    /** A word of a ring is leaving: the session is held until [wordGone], and the device counts as free. */
    @Synchronized
    fun wordLeaving() {
        words++
        publish()
    }

    @Synchronized
    fun wordGone() {
        words--
        publish()
    }

    private fun publish() {
        holding.value = oneToOne.value || group.value || groupUnfinished || words > 0
        engaged.value = oneToOne.value || group.value
    }
}
