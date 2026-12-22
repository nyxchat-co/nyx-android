package com.nyx.nyxchat.utils

import android.os.SystemClock

/** Milliseconds on the clock that keeps counting while the device sleeps and never goes back. */
fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
