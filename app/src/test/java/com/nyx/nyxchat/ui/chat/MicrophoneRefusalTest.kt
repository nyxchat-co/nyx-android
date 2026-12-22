package com.nyx.nyxchat.ui.chat

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.platform.openAppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The microphone's reason under the composer (`docs/protocols/attachments.md`, "On the device"): a refusal Android
 * will ask about again keeps "Allow microphone", one it will not points at Nyx's settings, whose
 * details screen the action opens; a grant shows nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class MicrophoneRefusalTest {

    @Test
    fun `should ask again after a refusal Android asks about again, and open the settings after one it does not`() {
        assertNull(microphoneRefusalOf(granted = true, canAskAgain = false))
        assertNull(microphoneRefusalOf(granted = true, canAskAgain = true))
        assertEquals(MicrophoneRefusal.ASK_AGAIN, microphoneRefusalOf(granted = false, canAskAgain = true))
        assertEquals(MicrophoneRefusal.OPEN_SETTINGS, microphoneRefusalOf(granted = false, canAskAgain = false))
    }

    @Test
    fun `should open Nyx's details screen in the settings`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        assertTrue(openAppSettings(activity))

        val started: Intent = shadowOf(activity).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals(Uri.fromParts("package", activity.packageName, null), started.data)
    }
}
