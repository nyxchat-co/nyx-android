package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.attachment.usecase.GetMediaQualityUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SetMediaQualityUseCase
import org.junit.Assert.assertEquals
import org.junit.Test

/** The media quality setting (`docs/protocols/attachments.md`, "On the device"): standard until the user chooses, kept across reads, and a damaged entry reads as standard. */
class MediaQualityRepositoryImplTest {

    private val preferences = InMemoryAutoDownloadPreferences()
    private val repository = MediaQualityRepositoryImpl(preferences)

    @Test
    fun `should be standard before the user chooses`() {
        assertEquals(MediaQuality.STANDARD, repository.quality())
    }

    @Test
    fun `should keep the level the user chose, in a repository built later`() {
        repository.setQuality(MediaQuality.HD)

        assertEquals(MediaQuality.HD, repository.quality())
        assertEquals(MediaQuality.HD, MediaQualityRepositoryImpl(preferences).quality())

        repository.setQuality(MediaQuality.STANDARD)
        assertEquals(MediaQuality.STANDARD, MediaQualityRepositoryImpl(preferences).quality())
    }

    @Test
    fun `should read an entry this build does not know as standard`() {
        listOf("ULTRA", "", "hd", "true").forEach { stored ->
            preferences.putString("media_quality", stored)

            assertEquals(stored, MediaQuality.STANDARD, repository.quality())
        }
    }

    @Test
    fun `should store the level by its name under one key, which the use cases read and write`() {
        SetMediaQualityUseCase(repository)(MediaQuality.HD)

        assertEquals(mapOf("media_quality" to "HD"), preferences.values)
        assertEquals(MediaQuality.HD, GetMediaQualityUseCase(repository)())
    }
}
