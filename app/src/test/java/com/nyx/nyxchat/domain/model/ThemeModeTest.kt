package com.nyx.nyxchat.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeModeTest {
    @Test
    fun `dark is the default`() {
        assertEquals(ThemeMode.DARK, ThemeMode.DEFAULT)
    }

    @Test
    fun `unset resolves to dark and a choice wins`() {
        listOf(
            null to true,
            "PURPLE" to true,
            "DARK" to true,
            "LIGHT" to false,
        ).forEach { (stored, expectedDark) ->
            val mode = ThemeMode.fromName(stored) ?: ThemeMode.DEFAULT
            assertEquals(stored.toString(), expectedDark, mode.isDark(systemDark = false))
            assertEquals(stored.toString(), expectedDark, mode.isDark(systemDark = true))
        }
        assertFalse((ThemeMode.fromName("SYSTEM") ?: ThemeMode.DEFAULT).isDark(systemDark = false))
        assertTrue((ThemeMode.fromName("SYSTEM") ?: ThemeMode.DEFAULT).isDark(systemDark = true))
    }

    @Test
    fun `dark and light ignore the phone, system follows it`() {
        assertTrue(ThemeMode.DARK.isDark(systemDark = false))
        assertTrue(ThemeMode.DARK.isDark(systemDark = true))
        assertFalse(ThemeMode.LIGHT.isDark(systemDark = false))
        assertFalse(ThemeMode.LIGHT.isDark(systemDark = true))
        assertTrue(ThemeMode.SYSTEM.isDark(systemDark = true))
        assertFalse(ThemeMode.SYSTEM.isDark(systemDark = false))
    }

    @Test
    fun `a stored name is taken only when it is one of ours`() {
        ThemeMode.entries.forEach { assertEquals(it, ThemeMode.fromName(it.name)) }
        assertNull(ThemeMode.fromName(null))
        assertNull(ThemeMode.fromName(""))
        assertNull(ThemeMode.fromName("dark"))
        assertNull(ThemeMode.fromName("PURPLE"))
    }
}
