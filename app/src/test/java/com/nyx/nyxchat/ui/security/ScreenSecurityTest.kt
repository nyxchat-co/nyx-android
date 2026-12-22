package com.nyx.nyxchat.ui.security

import android.app.Activity
import android.view.WindowManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The switch becomes the secure flag of a window, both ways. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ScreenSecurityTest {

    private val activity = Robolectric.buildActivity(Activity::class.java).create().get()

    private fun isSecure() = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test
    fun `should set the secure flag when the switch is on`() {
        activity.window.applyScreenSecurity(true)

        assertTrue(isSecure())
    }

    @Test
    fun `should clear the secure flag when the switch goes off`() {
        activity.window.applyScreenSecurity(true)

        activity.window.applyScreenSecurity(false)

        assertFalse(isSecure())
    }

    @Test
    fun `should keep the secure flag on a held window whatever the switch says`() {
        activity.window.applyScreenSecurity(false)

        val release = activity.window.holdSecure()
        activity.window.applyScreenSecurity(false)

        assertTrue(isSecure())

        release()

        assertFalse(isSecure())
    }
}
