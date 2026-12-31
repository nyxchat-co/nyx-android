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
import javax.crypto.Cipher

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PadFingerprintEffectTest {
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")

    @Test
    fun `a pad that goes takes the fingerprint prompt with it, and a late answer of it unlocks nothing`() {
        val pad = mutableStateOf(true)
        val login: LogInViewModel = mock()
        var up = 0
        var succeed: ((Cipher?) -> Unit)? = null
        ComposeSemanticsHost {
            if (pad.value) {
                PadFingerprintEffect(LogInUiState(showBiometricPrompt = true, biometricCipher = cipher), login) { _, _, _, onSucceeded, _ ->
                    up++
                    succeed = onSucceeded
                    { up-- }
                }
            }
        }.use { host ->
            assertEquals(1, up)

            pad.value = false
            host.settle()
            assertEquals(0, up)
            checkNotNull(succeed)(cipher)

            verify(login, never()).onBiometricSuccess(cipher)
        }
    }

    @Test
    fun `the answer of a prompt on the pad goes to the login`() {
        val login: LogInViewModel = mock()
        ComposeSemanticsHost {
            PadFingerprintEffect(LogInUiState(showBiometricPrompt = true, biometricCipher = cipher), login) { _, _, _, onSucceeded, _ ->
                onSucceeded(cipher)
                return@PadFingerprintEffect {}
            }
        }.use { verify(login).onBiometricSuccess(cipher) }
    }
}
