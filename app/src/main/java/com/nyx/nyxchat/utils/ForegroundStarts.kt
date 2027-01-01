package com.nyx.nyxchat.utils

import android.app.Service
import android.content.Context
import android.content.Intent

/**
 * The starts and stops of one foreground [service]. The platform ends the app that stops a service it was asked to start in the
 * foreground and has not yet, so a [stop] that comes before every start was answered waits for the last answer ([answered]).
 */
class ForegroundStarts(private val service: Class<out Service>) {
    /** Starts asked for that `onStartCommand` has not answered, and whether a stop waits for that. */
    private var unanswered = 0
    private var stopOwed = false

    /** False when the platform refused, because the app is not in the foreground. */
    @Synchronized
    fun start(context: Context, intent: Intent = Intent(context, service)): Boolean {
        val started = try {
            context.startForegroundService(intent)
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException
            null
        }
        // Also null with nothing thrown, as for a background app whose battery use is restricted: no `onStartCommand` follows
        if (started == null) return false
        unanswered++
        stopOwed = false
        return true
    }

    @Synchronized
    fun stop(context: Context) {
        if (unanswered > 0) stopOwed = true else context.stopService(Intent(context, service))
    }

    /**
     * A start went foreground or was refused. True when it was the last one and a stop waited for it: the service then stops
     * itself by that start's id, which leaves a start that is already on its way.
     */
    @Synchronized
    fun answered(): Boolean {
        unanswered = (unanswered - 1).coerceAtLeast(0)
        val stops = unanswered == 0 && stopOwed
        if (stops) stopOwed = false
        return stops
    }
}
