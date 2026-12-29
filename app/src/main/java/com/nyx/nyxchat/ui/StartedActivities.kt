package com.nyx.nyxchat.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.nyx.nyxchat.ui.call.CallActivity
import com.nyx.nyxchat.ui.gcall.GroupCallActivity

/**
 * Which of the app's activities are started, counted from the activity callbacks
 * with no delay. The process lifecycle holds RESUMED for about 700 ms after the last activity
 * stops, so it cannot tell whether a launch from the background would be refused, nor a call's window from the app's own.
 */
object StartedActivities {
    @Volatile
    private var call = 0

    @Volatile
    private var groupCall = 0

    @Volatile
    private var app = 0

    @Volatile
    private var appCreated = 0

    /** One other than the 1:1 call screen. */
    val any: Boolean get() = app > 0 || groupCall > 0

    /** A call's own window, 1:1 or group, and none of the app's others. */
    val onlyCall: Boolean get() = app == 0 && (call > 0 || groupCall > 0)

    /** The app has a window of its own besides a call's, on screen or not. */
    val appIsOpen: Boolean get() = appCreated > 0

    /** How many times a window of the app besides a call's has come on screen. */
    @Volatile
    var appStarts = 0
        private set

    fun install(application: Application) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                count(activity, 1)
                if (!activity.isCallWindow) appStarts++
            }

            override fun onActivityStopped(activity: Activity) = count(activity, -1)
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (!activity.isCallWindow) appCreated++
            }

            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                if (!activity.isCallWindow) appCreated--
            }
        })
    }

    private val Activity.isCallWindow: Boolean get() = this is CallActivity || this is GroupCallActivity

    private fun count(activity: Activity, change: Int) {
        when (activity) {
            is CallActivity -> call = (call + change).coerceAtLeast(0)
            is GroupCallActivity -> groupCall = (groupCall + change).coerceAtLeast(0)
            else -> app = (app + change).coerceAtLeast(0)
        }
    }
}
