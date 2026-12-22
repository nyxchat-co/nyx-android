package com.nyx.nyxchat.data.local.preferences

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ScreenSecurityStoreTest {
    private lateinit var preferences: KeyValueStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        preferences = context.getSharedPreferences("screen-security-store-test", Context.MODE_PRIVATE).asKeyValueStore()
        preferences.edit().clear().commit()
    }

    @Test
    fun `is on before any choice is made`() {
        assertTrue(ScreenSecurityStore(preferences).enabled.value)
    }

    @Test
    fun `keeps the switch off across a restart and goes back to on when reset`() {
        val store = ScreenSecurityStore(preferences)

        store.save(false)

        assertFalse(store.enabled.value)
        assertFalse(ScreenSecurityStore(preferences).enabled.value)
        preferences.edit().clear().commit()
        store.reset()
        assertEquals(true, store.enabled.value)
    }
}
