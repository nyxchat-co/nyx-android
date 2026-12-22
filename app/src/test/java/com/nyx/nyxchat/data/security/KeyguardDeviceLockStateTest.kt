package com.nyx.nyxchat.data.security

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** [KeyguardDeviceLockState] reads the system's answer, and never raises a warning it cannot be sure of. */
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
}
