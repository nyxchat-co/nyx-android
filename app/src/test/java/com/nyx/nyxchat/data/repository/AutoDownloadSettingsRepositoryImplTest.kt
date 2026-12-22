package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadRule
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadSettings
import com.nyx.nyxchat.domain.model.ConversationType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AutoDownloadSettingsRepositoryImpl] (`docs/protocols/attachments.md`, "On the device"): the defaults until a cell is set,
 * each cell kept on the device on its own, a value this build does not know read as the default,
 * and nothing to set for a whistle thread.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoDownloadSettingsRepositoryImplTest {

    private val preferences = InMemoryAutoDownloadPreferences()

    private fun TestScope.repository() = AutoDownloadSettingsRepositoryImpl(preferences, StandardTestDispatcher(testScheduler))

    @Test
    fun `should read the defaults of the table when nothing was set`() = runTest {
        // When
        val settings = repository().settings()

        // Then
        assertEquals(AutoDownloadSettings.DEFAULTS, settings)
        assertEquals(AutoDownloadRule.UNMETERED_ONLY, settings.rule(ConversationType.GROUP, AttachmentKind.IMAGE))
        assertEquals(AutoDownloadRule.NEVER, settings.rule(ConversationType.DIRECT, AttachmentKind.VIDEO))
    }

    @Test
    fun `should keep a cell that is set, for a new process too, and only that cell`() = runTest {
        // Given
        assertTrue(repository().setRule(ConversationType.DIRECT, AttachmentKind.VIDEO, AutoDownloadRule.UNMETERED_ONLY))

        // When - read by another instance, as after a new process start
        val settings = repository().settings()

        // Then
        assertEquals(AutoDownloadRule.UNMETERED_ONLY, settings.rule(ConversationType.DIRECT, AttachmentKind.VIDEO))
        assertEquals("the group cell of the same kind is its own", AutoDownloadRule.NEVER, settings.rule(ConversationType.GROUP, AttachmentKind.VIDEO))
        assertEquals(AutoDownloadSettings.DEFAULTS.direct - AttachmentKind.VIDEO, settings.direct - AttachmentKind.VIDEO)
        assertEquals(AutoDownloadSettings.DEFAULTS.group, settings.group)
    }

    @Test
    fun `should set nothing for a whistle thread, which never downloads on its own`() = runTest {
        // When
        val set = repository().setRule(ConversationType.WHISTLE, AttachmentKind.IMAGE, AutoDownloadRule.ALWAYS)

        // Then
        assertFalse(set)
        assertTrue(preferences.values.isEmpty())
        assertEquals(AutoDownloadRule.NEVER, repository().settings().rule(ConversationType.WHISTLE, AttachmentKind.IMAGE))
    }

    @Test
    fun `should read a value it does not know as the cell's default`() = runTest {
        // Given - a value a later build might write
        repository().setRule(ConversationType.GROUP, AttachmentKind.VOICE, AutoDownloadRule.NEVER)
        preferences.values.keys.single().let { preferences.values[it] = "WIFI_AND_ROAMING" }

        // When / Then
        assertEquals(AutoDownloadRule.ALWAYS, repository().settings().rule(ConversationType.GROUP, AttachmentKind.VOICE))
    }
}
