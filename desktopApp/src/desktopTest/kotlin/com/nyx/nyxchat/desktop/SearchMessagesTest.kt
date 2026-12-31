package com.nyx.nyxchat.desktop

import com.nyx.nyxchat.desktop.shell.ShellCommands
import com.nyx.nyxchat.ui.Destinations
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchMessagesTest {

    @Test
    fun `searching messages brings the list back where the open screen covers it`() = runBlocking {
        val cases = listOf(
            // two panes, the route on the right, whether the list has to come back
            Triple(true, Destinations.CHAT_ROUTE_WITH_MESSAGE, false),
            Triple(true, Destinations.ATTACHMENT_VIEWER_ROUTE, true),
            Triple(false, Destinations.CHAT_ROUTE_WITH_MESSAGE, true),
        )
        for ((twoPanes, route, back) in cases) {
            val commands = ShellCommands()

            commands.searchMessages(twoPanes, route)

            assertEquals("$twoPanes $route", back, withTimeoutOrNull(100) { commands.showList.first() } != null)
        }
    }
}
