package com.nyx.nyxchat.data.local.preferences

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.domain.model.MessageTextSize
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageTextSizeStoreTest {
    private lateinit var preferences: KeyValueStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        preferences = context.getSharedPreferences("message-text-size-store-test", Context.MODE_PRIVATE).asKeyValueStore()
        preferences.edit().clear().commit()
    }

    @Test
    fun `reads Normal before any choice is made`() {
        assertEquals(MessageTextSize.NORMAL, MessageTextSizeStore(preferences).size.value)
    }

    @Test
    fun `a saved size is the value at once and after the preferences are opened again, stored by name`() {
        val store = MessageTextSizeStore(preferences)

        store.save(MessageTextSize.EXTRA_LARGE)

        assertEquals(MessageTextSize.EXTRA_LARGE, store.size.value)
        assertEquals(MessageTextSize.EXTRA_LARGE, MessageTextSizeStore(preferences).size.value)
        assertEquals("EXTRA_LARGE", preferences.getString(MessageTextSizeStore.KEY, null))
    }

    @Test
    fun `a stored value that is not ours reads as Normal`() {
        preferences.edit().putString(MessageTextSizeStore.KEY, "HUGE").commit()

        assertEquals(MessageTextSize.NORMAL, MessageTextSizeStore(preferences).size.value)
    }
}
