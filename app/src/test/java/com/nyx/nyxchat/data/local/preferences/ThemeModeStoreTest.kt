package com.nyx.nyxchat.data.local.preferences

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.domain.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ThemeModeStoreTest {
    private lateinit var preferences: KeyValueStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        preferences = context.getSharedPreferences("theme-store-test", Context.MODE_PRIVATE).asKeyValueStore()
        preferences.edit().clear().commit()
    }

    @Test
    fun `reads Dark before any choice is made`() {
        assertEquals(ThemeMode.DARK, ThemeModeStore(preferences).mode.value)
    }

    @Test
    fun `a saved choice is the value at once and after the preferences are opened again`() {
        val store = ThemeModeStore(preferences)

        store.save(ThemeMode.LIGHT)

        assertEquals(ThemeMode.LIGHT, store.mode.value)
        assertEquals(ThemeMode.LIGHT, ThemeModeStore(preferences).mode.value)
        store.save(ThemeMode.SYSTEM)
        assertEquals(ThemeMode.SYSTEM, ThemeModeStore(preferences).mode.value)
    }

    @Test
    fun `a stored value that is not a mode reads as Dark`() {
        preferences.edit().putString(ThemeModeStore.KEY, "PURPLE").commit()

        assertEquals(ThemeMode.DARK, ThemeModeStore(preferences).mode.value)
    }

    @Test
    fun `a reset after the stored choice is removed goes back to Dark`() {
        val store = ThemeModeStore(preferences)
        store.save(ThemeMode.LIGHT)
        preferences.edit().remove(ThemeModeStore.KEY).commit()

        store.reset()

        assertEquals(ThemeMode.DARK, store.mode.value)
        assertEquals(ThemeMode.DARK, ThemeModeStore(preferences).mode.value)
    }
}
