package com.nyx.nyxchat.ui.platform

import android.Manifest
import android.app.KeyguardManager
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.FakePermissionDialog
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The system's permission question on a locked phone, where a call window shows and the question cannot. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PermissionRequestKeyguardTest {

    private val keyguard = shadowOf(RuntimeEnvironment.getApplication().getSystemService(KeyguardManager::class.java))

    @Test
    fun `a locked phone is unlocked before the question, and one that stays locked refuses`() {
        val granted = mapOf(Manifest.permission.RECORD_AUDIO to true)
        for (unlocks in listOf(true, false)) {
            val dialog = FakePermissionDialog(granted)
            val outcomes = mutableListOf<PermissionOutcome>()
            var ask: (List<AppPermission>) -> Unit = {}
            keyguard.setKeyguardLocked(true)
            ComposeSemanticsHost { dialog.Provide { ask = rememberPermissionRequest { outcomes += it } } }.use {
                ask(listOf(AppPermission.Microphone))
                assertEquals("asked over the keyguard", emptyList<List<String>>(), dialog.asked)
                assertEquals(0, outcomes.size)

                // Reports how the unlock the app asked for ended
                keyguard.setKeyguardLocked(!unlocks)

                assertEquals(if (unlocks) listOf(granted.keys.toList()) else emptyList(), dialog.asked)
                assertEquals(mapOf(AppPermission.Microphone to unlocks), outcomes.single().granted)
                assertEquals(true, outcomes.single().canAskAgain)
            }
        }
    }
}
