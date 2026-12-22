package com.nyx.nyxchat.data.tor

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** [DefaultTorNetwork]: no callback comes while there is no network, so the start has to be read. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class DefaultTorNetworkTest {

    @Test
    fun `with no default network at registration the phone reads as offline`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.getSystemService(ConnectivityManager::class.java)).apply {
            setDefaultNetworkActive(false)
            setActiveNetworkInfo(null)
        }

        assertFalse(DefaultTorNetwork(context).online.value)
    }
}
