package com.nyx.nyxchat.ui

import android.app.Activity
import android.app.Application
import com.nyx.nyxchat.ui.call.CallActivity
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

class StartedActivitiesTest {

    @Test
    fun `only a call's window counts as one while no other window of the app is started`() {
        val application: Application = mock()
        StartedActivities.install(application)
        val callbacks = argumentCaptor<Application.ActivityLifecycleCallbacks>().run {
            verify(application).registerActivityLifecycleCallbacks(capture())
            firstValue
        }
        val main: Activity = mock()
        for (call in listOf(mock<CallActivity>(), mock<GroupCallActivity>())) {
            assertEquals(false, StartedActivities.onlyCall)
            callbacks.onActivityStarted(call)
            assertEquals(true, StartedActivities.onlyCall)
            callbacks.onActivityStarted(main)
            assertEquals(false, StartedActivities.onlyCall)
            callbacks.onActivityStopped(main)
            callbacks.onActivityStopped(call)
        }
    }
}
