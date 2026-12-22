package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.domain.call.ScreenSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.navia_call.CallException
import uniffi.navia_call.ScreenKind
import uniffi.navia_call.ScreenSource

class ScreenSourceCatalogTest {

    private fun found(sources: List<ScreenSource>): ScreenSources.Found = ScreenSourceCatalog { sources }.load() as ScreenSources.Found

    @Test
    fun `screens and windows are listed apart, with the ids the library gave`() {
        val list = found(
            listOf(
                ScreenSource("s1", "Display 1", ScreenKind.SCREEN),
                ScreenSource("w1", "Notes", ScreenKind.WINDOW),
                ScreenSource("w2", "Terminal", ScreenKind.WINDOW),
            ),
        )

        assertEquals(listOf("s1"), list.screens.map { it.id })
        assertEquals(listOf("w1", "w2"), list.windows.map { it.id })
        assertTrue(list.screens.all { it.isScreen } && list.windows.none { it.isScreen })
    }

    @Test
    fun `the Nyx window is never offered, nor a window with no title`() {
        val list = found(
            listOf(
                ScreenSource("w1", NYX_WINDOW_TITLE, ScreenKind.WINDOW),
                ScreenSource("w2", "", ScreenKind.WINDOW),
                ScreenSource("w3", "Notes", ScreenKind.WINDOW),
            ),
        )

        assertEquals(listOf("w3"), list.windows.map { it.id })
    }

    @Test
    fun `a window of another app that merely starts like Nyx is offered`() {
        val list = found(listOf(ScreenSource("w1", "Nyx notes", ScreenKind.WINDOW)))

        assertEquals(listOf("w1"), list.windows.map { it.id })
    }

    @Test
    fun `a refused screen recording permission is its own answer`() {
        val answer = ScreenSourceCatalog { throw CallException.ScreenPermission("fixed") }.load()

        assertEquals(ScreenSources.PermissionDenied, answer)
    }

    @Test
    fun `any other capture failure is a failed listing`() {
        val answer = ScreenSourceCatalog { throw CallException.ScreenCapture("fixed") }.load()

        assertEquals(ScreenSources.Failed, answer)
    }
}
