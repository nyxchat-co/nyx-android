package com.nyx.nyxchat.ui

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.savedstate.read
import com.nyx.nyxchat.ui.chat.ChatScreen
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.navigation.pastPin

/** The chat screen at [Destinations.CHAT_ROUTE_WITH_MESSAGE], in the phone's one graph and in the desktop's right pane alike. */
fun NavGraphBuilder.chatDestination(navigationHandler: NavigationHandler) {
    pastPin(
        route = Destinations.CHAT_ROUTE_WITH_MESSAGE,
        arguments = listOf(
            navArgument("conversationId") { type = NavType.StringType },
            navArgument("messageId") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
        ),
    ) { entry ->
        ChatScreen(
            conversationId = entry.arguments?.read { getStringOrNull("conversationId") }.orEmpty(),
            scrollToMessageId = entry.arguments?.read { getStringOrNull("messageId") },
            navigationHandler = navigationHandler,
        )
    }
}
