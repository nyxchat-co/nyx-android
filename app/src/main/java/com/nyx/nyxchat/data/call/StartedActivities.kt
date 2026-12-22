package com.nyx.nyxchat.data.call

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.nyx.nyxchat.ui.call.CallActivity

/**
 * How many activities other than the call screen are started, counted from the activity callbacks
 * with no delay. The process lifecycle holds RESUMED for about 700 ms after the last activity
 * stops, so it cannot tell whether a launch from the background would be refused.
 */
object StartedActivities {
    @Volatile
    private var count = 0

    val any: Boolean get() = count > 0

    fun install(application: Application) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity !is CallActivity) count++
            }

            override fun onActivityStopped(activity: Activity) {
                if (activity !is CallActivity) count = (count - 1).coerceAtLeast(0)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
