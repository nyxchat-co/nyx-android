package com.nyx.nyxchat.ui.login

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Cipher

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class BiometricPromptTest {
    // The library drops such a request and calls nobody back, which would leave the login waiting for a prompt that never shows
    @Test
    fun `a window that has saved its state says it cannot host a prompt`() {
        val window = Robolectric.buildActivity(FragmentActivity::class.java).create().start().resume().pause().saveInstanceState(Bundle())

        assertNull(showBiometricPrompt(window.get(), Cipher.getInstance("AES/GCM/NoPadding"), "subtitle", {}, {}))
    }
}
