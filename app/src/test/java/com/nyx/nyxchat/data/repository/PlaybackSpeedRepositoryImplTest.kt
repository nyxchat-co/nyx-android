package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackSpeedRepositoryImplTest {

    private val preferences = InMemoryAutoDownloadPreferences()
    private val repository = PlaybackSpeedRepositoryImpl(preferences)

    @Test
    fun `should read as never chosen before the user picks a speed`() {
        assertNull(repository.speed())
    }

    @Test
    fun `should give back the speed that was set, to a repository built later`() {
        repository.setSpeed(2f)

        assertEquals(2f, PlaybackSpeedRepositoryImpl(preferences).speed())
    }

    @Test
    fun `should read a damaged entry as never chosen`() {
        preferences.putString("voice_playback_speed", "fast")

        assertNull(repository.speed())
    }
}
