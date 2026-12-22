package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class DefaultChatTimerRepositoryImplTest {

    private val preferences = InMemoryAutoDownloadPreferences()
    private val repository = DefaultChatTimerRepositoryImpl(preferences)

    @Test
    fun `reads off before the user chooses, and for an entry that is not one of the choices`() {
        listOf(null, "yes", "-5", "7").forEach { stored ->
            val prefs = InMemoryAutoDownloadPreferences()
            stored?.let { prefs.putString("default_chat_timer_secs", it) }

            assertEquals("stored $stored", 0, DefaultChatTimerRepositoryImpl(prefs).secs())
        }
    }

    @Test
    fun `keeps a chosen lifetime`() {
        repository.setSecs(86_400)

        assertEquals(86_400, repository.secs())
    }
}
