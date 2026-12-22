package com.nyx.nyxchat.ui.modal

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.push.model.GooglePush
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class GlobalModalsTest {
    @Test
    fun `should ask about a push app without saying instead of Google where Google's push is absent`() {
        val withGoogle = "Nyx can wake this phone through ntfy instead of Google. ntfy will see when a notification arrives, never what it says."
        val withoutGoogle = "Nyx can wake this phone through ntfy. ntfy will see when a notification arrives, never what it says."
        val context = ApplicationProvider.getApplicationContext<Context>()

        listOf(
            GooglePush.AVAILABLE to withGoogle,
            GooglePush.NO_PLAY_SERVICES to withGoogle,
            GooglePush.ABSENT to withoutGoogle,
        ).forEach { (googlePush, text) ->
            assertEquals("$googlePush", text, context.getString(consentMessageRes(googlePush), "ntfy"))
        }
    }
}
