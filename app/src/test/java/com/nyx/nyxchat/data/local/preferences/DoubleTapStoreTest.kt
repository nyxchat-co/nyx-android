package com.nyx.nyxchat.data.local.preferences

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.model.DoubleTapKind
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DoubleTapStoreTest {
    private lateinit var preferences: KeyValueStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        preferences = context.getSharedPreferences("double-tap-store-test", Context.MODE_PRIVATE).asKeyValueStore()
        preferences.edit().clear().commit()
    }

    @Test
    fun `reads React with the heart before any choice is made`() {
        assertEquals(DoubleTapChoice(DoubleTapKind.REACT, "❤️"), DoubleTapStore(preferences).choice.value)
    }

    @Test
    fun `a saved choice is the value at once and after the preferences are opened again, stored by name`() {
        val store = DoubleTapStore(preferences)
        val choice = DoubleTapChoice(DoubleTapKind.REACT, "🙏")

        store.save(choice)

        assertEquals(choice, store.choice.value)
        assertEquals(choice, DoubleTapStore(preferences).choice.value)
        assertEquals("REACT", preferences.getString(DoubleTapStore.KEY_KIND, null))
    }

    @Test
    fun `a stored action or emoji that is not ours reads as the default`() {
        preferences.edit().putString(DoubleTapStore.KEY_KIND, "SHAKE").putString(DoubleTapStore.KEY_EMOJI, "🦆").commit()

        assertEquals(DoubleTapChoice.DEFAULT, DoubleTapStore(preferences).choice.value)
    }
}
