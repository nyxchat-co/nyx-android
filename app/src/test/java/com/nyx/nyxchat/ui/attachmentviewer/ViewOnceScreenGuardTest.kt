package com.nyx.nyxchat.ui.attachmentviewer

import android.app.Activity
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What keeps a view-once look out of every capture and ends it when the screen leaves the foreground. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ViewOnceScreenGuardTest {

    private val secure = WindowManager.LayoutParams.FLAG_SECURE

    private fun activity(): Activity = Robolectric.buildActivity(Activity::class.java).create().get()

    private fun Activity.isSecure() = window.attributes.flags and secure != 0

    @Test
    fun `should make the window secure for a view-once item`() {
        val activity = activity()

        secureWhileViewed(activity.window, viewOnce = true) { false }

        assertTrue(activity.isSecure())
    }

    @Test
    fun `should leave the window alone for an item that is not view-once`() {
        val activity = activity()

        secureWhileViewed(activity.window, viewOnce = false) { false }

        assertFalse(activity.isSecure())
    }

    @Test
    fun `should hand the window back to the switch when the look ends`() {
        val switchOn = activity()
        val switchOff = activity()

        secureWhileViewed(switchOn.window, viewOnce = true) { true }()
        secureWhileViewed(switchOff.window, viewOnce = true) { false }()

        assertTrue("the switch keeps the flag it set", switchOn.isSecure())
        assertFalse("with the switch off nothing keeps the flag", switchOff.isSecure())
    }

    @Test
    fun `should end the look when the screen stops and not when the phone turns`() {
        var stops = 0
        var turning = false
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.addObserver(endLookWhenStopped(changingConfigurations = { turning }, onStopped = { stops++ }))
        owner.registry.currentState = Lifecycle.State.RESUMED

        turning = true
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertEquals("a configuration change is not the end of the look", 0, stops)

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        turning = false
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        assertEquals(0, stops)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertEquals(1, stops)
    }
}
