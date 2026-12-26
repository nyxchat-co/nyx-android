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
    override val isCallEngaged: StateFlow<Boolean> = engaged.asStateFlow()

    /** A group call holds the device; a 1:1 call is answered busy and cannot start meanwhile. */
    val groupEngaged: Boolean get() = group.value

    /** A 1:1 call holds the device; a group call cannot start meanwhile. */
    val oneToOneEngaged: Boolean get() = oneToOne.value

    /** The ring of a push rings here and no offer was read for it yet. Read on every push, before any key is there. */
    @Volatile
    var genericRing: Boolean = false
        internal set

    internal fun set(value: Boolean) {
        oneToOne.value = value
        engaged.value = value || group.value
    }

    fun setGroup(value: Boolean) {
        group.value = value
        engaged.value = value || oneToOne.value
    }
}
