package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.model.ThemeMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** The palette choice travels in a backup, and only as a mode of ours. */
class ThemeModeBackupTest {
    private val preferences = mock<UserPreferences>()
    private val store = UserBackupPrefsStore(preferences, mock(), com.nyx.nyxchat.data.tor.MediatorRouteStore(com.nyx.nyxchat.data.tor.FakeKeyValueStore()), { mock() })

    @Test
    fun `the key is one an archive carries, and survives the allow-list`() {
        assertTrue(BackupPrefKeys.isCarriedString(BackupPrefKeys.THEME_MODE))
        val filtered = BackupPrefKeys.filter(BackupPrefs(strings = mapOf(BackupPrefKeys.THEME_MODE to "LIGHT", "not_ours" to "x")))
        assertEquals(mapOf(BackupPrefKeys.THEME_MODE to "LIGHT"), filtered.strings)
    }

    @Test
    fun `an export carries the stored choice`() = runTest {
        whenever(preferences.getString(eq(BackupPrefKeys.THEME_MODE), anyOrNull())).thenReturn("SYSTEM")

        assertEquals("SYSTEM", store.read().strings[BackupPrefKeys.THEME_MODE])
    }

    @Test
    fun `an export of a phone that never chose carries nothing`() = runTest {
        assertFalse(BackupPrefKeys.THEME_MODE in store.read().strings)
    }

    @Test
    fun `a restore applies the carried choice`() = runTest {
        ThemeMode.entries.forEach { mode ->
            store.write(BackupPrefs(strings = mapOf(BackupPrefKeys.THEME_MODE to mode.name)))

            verify(preferences).saveThemeMode(mode)
        }
    }

    @Test
    fun `a restore leaves the choice alone when the archive names no mode`() = runTest {
        store.write(BackupPrefs(strings = mapOf(BackupPrefKeys.THEME_MODE to "PURPLE")))
        store.write(BackupPrefs(strings = mapOf(BackupPrefKeys.THEME_MODE to "")))

        verify(preferences, never()).saveThemeMode(any())
        verify(preferences, never()).saveString(eq(BackupPrefKeys.THEME_MODE), any())
    }

    @Test
    fun `undoing a restore removes the carried choice through the preferences`() = runTest {
        store.remove(listOf(BackupPrefKeys.THEME_MODE))

        verify(preferences).removeValue(BackupPrefKeys.THEME_MODE)
    }
}
