package com.nyx.nyxchat.ui.storage

import android.content.Context
import android.text.format.Formatter
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class StorageTextTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `zero bytes read as a number`() {
        assertEquals("0 B", Formatter.formatShortFileSize(context, 0))
    }

    @Test
    fun `a chat row subtitle holds the message count and no size`() {
        val subtitle = context.resources.getQuantityString(R.plurals.storage_message_count, 46, 46)

        assertEquals("46 messages", subtitle)
    }
}
