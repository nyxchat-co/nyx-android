package com.nyx.nyxchat.domain.gcall

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What this run of the app learnt about the group calls beyond their rows (`docs/protocols/group-calls.md`, "The strip"): the calls a
 * strip hid, which no strip, header or tap follows again, and the calls we left while others were still in them, which count as
 * live for [LEFT_LIVE_MS] after we left, until a room answer says it is empty. Nothing of it is stored.
 */
@Singleton
class GroupCallSightings @Inject constructor() {
    private val mutableHidden = MutableStateFlow<Set<String>>(emptySet())
    val hidden: StateFlow<Set<String>> = mutableHidden

    private val leftAt = ConcurrentHashMap<String, Long>()

    fun hide(callId: String) = mutableHidden.update { it + callId }

    /** We left [callId] at [atMs] with others still in it: it shows again, and a tap joins it, for [LEFT_LIVE_MS]. */
    fun leftLive(callId: String, atMs: Long) {
        leftAt[callId] = atMs
        mutableHidden.update { it - callId }
    }

    /** When we left [callId] with others in it, if we did. */
    fun leftLiveAt(callId: String): Long? = leftAt[callId]

    companion object {
        /** How long a call we left with others in it counts as live against answers that are unknown; an empty answer ends it. */
        const val LEFT_LIVE_MS = 120_000L
    }
}
