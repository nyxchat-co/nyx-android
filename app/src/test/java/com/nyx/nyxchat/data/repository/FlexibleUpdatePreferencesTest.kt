package com.nyx.nyxchat.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The dismissed update version is kept across instances, and an older dismissal never lowers it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class FlexibleUpdatePreferencesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `nothing is dismissed at first`() {
        assertEquals(0, FlexibleUpdatePreferences(context).dismissedVersionCode())
    }

    @Test
    fun `a dismissal is remembered by a new instance`() {
        FlexibleUpdatePreferences(context).dismiss(57)

        assertEquals(57, FlexibleUpdatePreferences(context).dismissedVersionCode())
    }

    @Test
    fun `a dismissal of an older version does not lower the newer one`() {
        val preferences = FlexibleUpdatePreferences(context)
        preferences.dismiss(58)

        preferences.dismiss(57)

        assertEquals(58, preferences.dismissedVersionCode())
    }
}
