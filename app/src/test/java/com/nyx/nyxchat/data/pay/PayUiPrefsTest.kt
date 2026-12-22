package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PayUiPrefsTest {
    private val stored = mutableMapOf<String, String>()
    private val prefs = PayUiPrefs(
        object : AutoDownloadPreferences {
            override fun getString(key: String) = stored[key]

            override fun putString(key: String, value: String) {
                stored[key] = value
            }
        },
    )

    @Test
    fun `an enforce flag no session has set yet counts as enforced, and only a session turns it off`() {
        assertTrue(prefs.enforced())

        prefs.setEnforced(false)
        assertFalse(prefs.enforced())

        prefs.setEnforced(true)
        assertTrue(prefs.enforced())
    }
}
