package com.nyx.nyxchat.ui.login

import androidx.compose.runtime.mutableStateOf
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PhoneUnlockEffectTest {
    @Test
    fun `a pad that goes takes the phone's prompt and the PIN on hold with it`() {
        val pad = mutableStateOf(true)
        val login: LogInViewModel = mock()
        var up = 0
        ComposeSemanticsHost {
            if (pad.value) {
                PhoneUnlockEffect(due = true, login) { _, _, _ ->
                    up++
                    { up-- }
                }
            }
        }.use { host ->
            assertEquals(1, up)
            verify(login, never()).onPhoneUnlockAnswered(unlocked = false)

            pad.value = false
            host.settle()
            assertEquals(0, up)
            verify(login).onPhoneUnlockAnswered(unlocked = false)
        }
    }
}
