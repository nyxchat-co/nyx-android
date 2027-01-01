package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.R
import com.nyx.nyxchat.resources.AndroidResources
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class DesktopTrayTest {
    @Test
    fun `the tray menu is written again in a language picked later`() = runBlocking {
        val language = MutableStateFlow(Locale.ENGLISH)
        val shown = mutableListOf<String>()
        val tray = DesktopTray()
        tray.worded(R.string.tray_quit) { shown += it }
        val following = launch(Dispatchers.Unconfined) { tray.follow(language) }

        language.value = Locale.GERMAN
        following.cancel()

        assertEquals(listOf(Locale.ENGLISH, Locale.GERMAN).map { AndroidResources.string(R.string.tray_quit, it) }, shown)
    }
}
