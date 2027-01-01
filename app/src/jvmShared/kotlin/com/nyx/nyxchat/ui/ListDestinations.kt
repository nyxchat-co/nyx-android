package com.nyx.nyxchat.ui

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.nyx.nyxchat.ui.archive.ArchivedChatsScreen
import com.nyx.nyxchat.ui.archive.ArchivedChatsViewModel
import com.nyx.nyxchat.ui.attachmentviewer.AttachmentViewerScreen
import com.nyx.nyxchat.ui.attachmentviewer.AttachmentViewerViewModel
import com.nyx.nyxchat.ui.groupmembers.GroupMembersScreen
import com.nyx.nyxchat.ui.groupmembers.GroupMembersViewModel
import com.nyx.nyxchat.ui.hidden.HiddenChatsScreen
import com.nyx.nyxchat.ui.media.ConversationMediaScreen
import com.nyx.nyxchat.ui.media.ConversationMediaViewModel
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.navigation.pastPin

/** The archive at [Destinations.ARCHIVED_CHATS_ROUTE]; the flag of whistles or chats arrives through the saved state. */
fun NavGraphBuilder.archivedChatsDestination() {
    pastPin(
        route = Destinations.ARCHIVED_CHATS_ROUTE,
        arguments = listOf(navArgument(ArchivedChatsViewModel.ARG_WHISTLES) { type = NavType.BoolType }),
    ) {
        ArchivedChatsScreen()
    }
}

fun NavGraphBuilder.hiddenChatsDestination(navigationHandler: NavigationHandler) {
    pastPin(Destinations.HIDDEN_CHATS) {
        HiddenChatsScreen(navigationHandler = navigationHandler)
    }
}

/** The viewer at [Destinations.ATTACHMENT_VIEWER_ROUTE]; the ids and the origin arrive through the saved state. */
fun NavGraphBuilder.attachmentViewerDestination() {
    pastPin(
        route = Destinations.ATTACHMENT_VIEWER_ROUTE,
        arguments = listOf(
            navArgument(AttachmentViewerViewModel.ARG_CONVERSATION_ID) { type = NavType.StringType },
            navArgument(AttachmentViewerViewModel.ARG_ATTACHMENT_ID) { type = NavType.StringType },
            navArgument(AttachmentViewerViewModel.ARG_FROM_CHAT) {
                type = NavType.BoolType
                defaultValue = false
            },
        ),
    ) {
        AttachmentViewerScreen()
    }
}

/** The media, links and files of one conversation; its id arrives through the saved state. */
fun NavGraphBuilder.conversationMediaDestination() {
    pastPin(
        route = Destinations.CONVERSATION_MEDIA_ROUTE,
        arguments = listOf(navArgument(ConversationMediaViewModel.ARG_CONVERSATION_ID) { type = NavType.StringType }),
    ) {
        ConversationMediaScreen()
    }
}

/** What the member picker's route carries, for both apps. */
fun groupMembersArguments() = listOf(
    navArgument(GroupMembersViewModel.ARG_GROUP_ID) { type = NavType.StringType },
    navArgument(Destinations.SAME_MEMBERS_ARG) {
        type = NavType.StringType
        nullable = true
        defaultValue = null
    },
)

/** The member picker of a group; the group id arrives through the saved state. */
fun NavGraphBuilder.groupMembersDestination() {
    pastPin(
        route = Destinations.GROUP_MEMBERS_ROUTE,
        arguments = groupMembersArguments(),
    ) {
        GroupMembersScreen()
    }
}
