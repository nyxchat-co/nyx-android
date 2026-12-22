package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSource
import com.nyx.nyxchat.domain.linkpreview.usecase.BuildLinkPreviewUseCase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

/** Both privacy switches start off, and a damaged entry reads as off. */
class KeyboardAndLinkPreviewSettingsTest {

    private val preferences = InMemoryAutoDownloadPreferences()

    @Test
    fun `should have link previews off before the user chooses`() {
        assertFalse(LinkPreviewSettingRepositoryImpl(preferences).isEnabled())
    }

    @Test
    fun `should fetch no link preview at all while the setting was never touched`() = runTest {
        val source: LinkPreviewSource = mock()
        val useCase = BuildLinkPreviewUseCase(LinkPreviewSettingRepositoryImpl(preferences), source, mock())

        assertNull(useCase(BuildLinkPreviewUseCase.Params("https://example.org/a", isWhistle = false)))

        verify(source, never()).fetch(any())
    }

    @Test
    fun `should read a damaged link preview entry as off`() {
        preferences.putString("link_previews_enabled", "yes")

        assertFalse(LinkPreviewSettingRepositoryImpl(preferences).isEnabled())
    }

    @Test
    fun `should keep a link preview switch the user turned on`() {
        val repository = LinkPreviewSettingRepositoryImpl(preferences)

        repository.setEnabled(true)

        assertTrue(repository.isEnabled())
    }

    @Test
    fun `should have the incognito keyboard off before the user chooses`() {
        assertFalse(IncognitoKeyboardSettingRepositoryImpl(preferences).isEnabled())
    }

    @Test
    fun `should keep the incognito keyboard switch, and read a damaged entry as off`() {
        val repository = IncognitoKeyboardSettingRepositoryImpl(preferences)

        repository.setEnabled(true)
        assertTrue(repository.isEnabled())
        assertEquals("true", preferences.getString("incognito_keyboard_enabled"))

        preferences.putString("incognito_keyboard_enabled", "1")
        assertFalse(repository.isEnabled())
    }
}
