package com.nyx.nyxchat.ui

import androidx.navigation.NavOptionsBuilder

/**
 * The options of a navigation to a chat that a connection flow ends in: the new-contact screen (the
 * contact list, the scanner, the code to show) is taken off the back stack, so Back from the chat
 * lands where the flow began, on the chat list or the whistles list, not on the scanner. The screen
 * may not be on the stack (an invitation accepted from a modal on any other screen): then nothing is
 * popped and the chat opens on top. Not single-top: once the screen is popped, a chat the invite link
 * opened it over would be the top entry, and single-top would keep that chat's view model and show
 * it in place of the new one. A repeat is held off by the callers, which run once while loading.
 */
fun NavOptionsBuilder.leaveNewContact() {
    popUpTo(Destinations.NEW_CONTACT) { inclusive = true }
}
