package com.nyx.nyxchat.data.wake

/** Schedules the wake job while the wake store holds a slot, and cancels it when it holds none. */
interface WakeLogScheduler {
    fun sync()
}
