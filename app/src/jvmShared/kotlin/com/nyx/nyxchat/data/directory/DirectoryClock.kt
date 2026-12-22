package com.nyx.nyxchat.data.directory

/**
 * The time a signed directory's `expires_at` is judged by: the device's wall clock. A seam for
 * tests; `WhistleModule` provides `System.currentTimeMillis`.
 */
fun interface DirectoryClock {
    fun now(): Long
}
