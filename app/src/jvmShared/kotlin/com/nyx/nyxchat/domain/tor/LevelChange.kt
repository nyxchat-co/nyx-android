package com.nyx.nyxchat.domain.tor

/** Whether a change of the privacy level runs or waits, for code that decides at a call and cannot collect a flow. */
interface LevelChange {
    val isSwitching: Boolean
}
