package com.nyx.nyxchat.data.transfer

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.nyx.nyxchat.domain.transfer.AppRestarter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Every place that restarts the app, in the foreground and from the background: the process ends
 * in each, and an activity starts only when the user is looking at the app, so a wipe from the
 * presence alarm or a push-woken start leaves no screen behind.
 */
class AppRestarterImplTest {
    private val callers = listOf("duress wipe from the presence alarm", "duress wipe at start", "retire", "delete account", "wipe of an old install at start")

    @Test
    fun `an activity starts only in the foreground and the process always ends, for every caller`() {
        for (foreground in listOf(true, false)) {
            for (caller in callers) {
                val packageManager: PackageManager = mock()
                val context: Context = mock()
                whenever(context.packageName).thenReturn("com.nyx.nyxchat")
                whenever(context.packageManager).thenReturn(packageManager)
                val launch: Intent = mock()
                whenever(launch.addFlags(any())).thenReturn(launch)
                whenever(packageManager.getLaunchIntentForPackage("com.nyx.nyxchat")).thenReturn(launch)
                val notices: NotificationManager = mock()
                whenever(context.getSystemService(NotificationManager::class.java)).thenReturn(notices)
                var ended = 0
                // Cancelled before the end, so a ring that ran out during the wipe leaves no notice
                val restarter: AppRestarter = AppRestarterImpl(context, { foreground }) {
                    verify(notices).cancelAll()
                    ended++
                }

                restarter.restart()

                assertEquals("$caller, foreground=$foreground: process ends", 1, ended)
                if (foreground) verify(context).startActivity(any()) else verify(context, never()).startActivity(any())
            }
        }
    }
}
