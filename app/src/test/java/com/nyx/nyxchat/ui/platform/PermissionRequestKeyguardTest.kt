package com.nyx.nyxchat.ui.platform

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.FakePermissionDialog
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doReturnConsecutively
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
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

    @Test
    fun `an unlock that ends after the screen is gone asks nothing`() {
        val dialog = FakePermissionDialog(mapOf(Manifest.permission.RECORD_AUDIO to true))
        var ask: (List<AppPermission>) -> Unit = {}
        keyguard.setKeyguardLocked(true)
        ComposeSemanticsHost { dialog.Provide { ask = rememberPermissionRequest {} } }.use { ask(listOf(AppPermission.Microphone)) }

        keyguard.setKeyguardLocked(false)

        assertEquals(emptyList<List<String>>(), dialog.asked)
    }

    @Test
    fun `an unlock request that fails counts as refused only while the phone is locked`() {
        for (stillLocked in listOf(true, false)) {
            val manager: KeyguardManager = mock { on { isKeyguardLocked } doReturnConsecutively listOf(true, stillLocked) }
            val activity: Activity = mock { on { getSystemService(KeyguardManager::class.java) } doReturn manager }
            val ends = mutableListOf<String>()
            activity.afterUnlock(refused = { ends += "refused" }) { ends += "unlocked" }

            val callback = argumentCaptor<KeyguardManager.KeyguardDismissCallback>()
            verify(manager).requestDismissKeyguard(eq(activity), callback.capture())
            callback.firstValue.onDismissError()

            assertEquals(listOf(if (stillLocked) "refused" else "unlocked"), ends)
        }
    }
}
