package com.nyx.nyxchat.data.security

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import com.nyx.nyxchat.TestNyxChatApplication
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** [KeyguardDeviceLockState] reads the system's answer, and never raises a warning it cannot be sure of. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class KeyguardDeviceLockStateTest {

    private val keyguard: KeyguardManager = mock()

    private fun state(service: Any? = keyguard) = KeyguardDeviceLockState(
        object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getSystemService(name: String): Any? = if (name == Context.KEYGUARD_SERVICE) service else super.getSystemService(name)
        },
    )

    @Test
    fun `should report a lock screen when the device is secure`() {
        whenever(keyguard.isDeviceSecure).thenReturn(true)

        assertTrue(state().hasSecureLockScreen())
    }

    @Test
    fun `should report none when the device is not secure`() {
        whenever(keyguard.isDeviceSecure).thenReturn(false)

        assertFalse(state().hasSecureLockScreen())
    }

    @Test
    fun `should not warn when the system cannot say`() {
        assertTrue(state(service = null).hasSecureLockScreen())
        whenever(keyguard.isDeviceSecure).thenThrow(SecurityException("denied"))
        assertTrue(state().hasSecureLockScreen())
    }

    @Test
    fun `should read the phone as locked when the system cannot say`() {
        assertTrue(state(service = null).isKeyguardLocked())
    }

    @Test
    fun `should read the phone's lock again as the person gets past it`() = runTest {
        val application = RuntimeEnvironment.getApplication()
        whenever(keyguard.isKeyguardLocked).thenReturn(true)
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { state().keyguardLocked().toList(seen) }

        whenever(keyguard.isKeyguardLocked).thenReturn(false)
        application.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(application.mainLooper).idle()

        assertEquals(listOf(true, false), seen)
    }
}
