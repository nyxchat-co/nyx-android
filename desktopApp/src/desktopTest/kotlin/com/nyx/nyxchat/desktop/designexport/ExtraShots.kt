@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.nyx.nyxchat.desktop.designexport

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.R
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.desktop.paneDestinations
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.domain.model.MuteDuration
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.chat.components.ChatStatusBanner
import com.nyx.nyxchat.ui.chats.ChatsScreen
import com.nyx.nyxchat.ui.chats.components.NewChatChooserContent
import com.nyx.nyxchat.ui.chat.components.AttachSheetContent
import com.nyx.nyxchat.ui.components.AcceptInvitationModal
import com.nyx.nyxchat.ui.components.ChatMenuModal
import com.nyx.nyxchat.ui.components.ConnectionStrip
import com.nyx.nyxchat.ui.components.CreateGroupModal
import com.nyx.nyxchat.ui.components.DeleteConfirmationModal
import com.nyx.nyxchat.ui.components.DeleteConfirmationType
import com.nyx.nyxchat.ui.components.GroupInviteModal
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.InviteConnectionModal
import com.nyx.nyxchat.ui.components.MuteSheet
import com.nyx.nyxchat.ui.inapp.NyxNotificationHost
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.platform.AppPermission
import com.nyx.nyxchat.ui.settings.components.LockTimeoutModal
import com.nyx.nyxchat.ui.update.UpdateReadOnlyBanner
import com.nyx.nyxchat.ui.update.UpdateRequiredSheet
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerAction

private const val PANE = "com.nyx.nyxchat.desktop.paneDestinations"

private class PaneShot(val flow: String, val screen: String, val state: String, val route: String, val source: String, val description: String)

/** The screens of the right pane, each opened on its own route in the same graph the window uses. */
internal fun paneShots(component: DesktopComponent) {
    val shots = listOf(
        PaneShot("chat", "media-links-files", "default", Destinations.conversationMediaRoute(Fake.alexChat), "com.nyx.nyxchat.ui.media.ConversationMediaScreen", "Everything shared in one chat, split into media, links and files."),
        PaneShot("groups", "group-members", "default", Destinations.groupMembersRoute(Fake.teamChat), "com.nyx.nyxchat.ui.groupmembers.GroupMembersScreen", "The members of a group: who is in it and who can be invited."),
        PaneShot("home", "archived-chats", "default", Destinations.archivedChatsRoute(false), "com.nyx.nyxchat.ui.archive.ArchivedChatsScreen", "Chats the person moved out of the main list."),
        PaneShot("home", "hidden-chats", "default", Destinations.HIDDEN_CHATS, "com.nyx.nyxchat.ui.hidden.HiddenChatsScreen", "Chats that stay out of every list until the secret code reveals them."),
        PaneShot("settings", "change-pin", "default", Destinations.CHANGE_PIN, "com.nyx.nyxchat.ui.pinsetup.ChangePinScreen", "Changing the PIN: the current one first, then the new one twice."),
        PaneShot("settings", "duress-pin", "default", Destinations.DURESS_PIN, "com.nyx.nyxchat.ui.duress.DuressPinScreen", "Setting the second PIN that wipes the account when it is entered."),
        PaneShot("settings", "secret-code", "default", Destinations.HIDDEN_CODE, "com.nyx.nyxchat.ui.hidden.HiddenCodeScreen", "Choosing the secret code that reveals hidden chats."),
        PaneShot("settings", "privacy-level", "default", Destinations.TOR_SETTINGS, "com.nyx.nyxchat.ui.settings.tor.TorSettingsScreen", "The privacy level of the account and how the connection to the server is made."),
        PaneShot("settings", "licences", "default", Destinations.LICENCES, "com.nyx.nyxchat.ui.settings.licences.LicencesScreen", "The third-party notices."),
        PaneShot("settings", "linked-devices", "default", Destinations.LINKED_DEVICES, "com.nyx.nyxchat.desktop.paneDestinations", "What a linked desktop knows of its account: the history that came from the main device."),
    )
    for (s in shots.filter { !PHONE || it.screen != "linked-devices" }) {
        capture(Shot(s.flow, s.screen, s.state, s.source, s.description)) { mode -> PaneStage(component, mode, s.route) }
    }
}

@Composable
internal fun PaneStage(component: DesktopComponent, mode: ThemeMode, route: String) {
    Stage(component, mode) { PaneHost(route) }
}

/** Sheets, modals and banners over the real chat list, which is what they open over in the window. */
internal fun surfaceShots(component: DesktopComponent) {
    val chat = Fake.chats().first().conversation
    fun over(flow: String, screen: String, state: String, source: String, description: String, act: androidx.compose.ui.test.SkikoComposeUiTest.() -> Unit = {}, content: @Composable () -> Unit) =
        capture(Shot(flow, screen, state, source, description), act = act) { mode ->
            Stage(component, mode) {
                Box(Modifier.fillMaxSize()) {
                    if (flow == "chat") PaneHost(Destinations.chatRoute(Fake.alexChat)) else ChatsScreen()
                    content()
                }
            }
        }
    over("contacts-invites", "invite-connection", "default", "com.nyx.nyxchat.ui.components.InviteConnectionModal", "Naming a new contact before sending the invitation.") {
        InviteConnectionModal("Alex", false, null, {}, {}, {})
    }
    over("contacts-invites", "accept-invitation", "default", "com.nyx.nyxchat.ui.components.AcceptInvitationModal", "An invitation arrived: accept it or ignore it.") {
        AcceptInvitationModal("Alex", "Hi, it is Alex from the design team", false, false, null, {}, {})
    }
    over("contacts-invites", "accept-invitation", "from-code", "com.nyx.nyxchat.ui.components.AcceptInvitationModal", "An invitation that came from a one-time word code.") {
        AcceptInvitationModal("Sam", null, true, false, null, {}, {})
    }
    over(
        "groups",
        "create-group",
        "default",
        "com.nyx.nyxchat.ui.components.CreateGroupModal",
        if (PHONE) "Naming a new group and choosing its picture." else "Naming a new group and choosing who is in it.",
        // Only a window picks people here
        act = { if (!PHONE) listOf("Alex", "Jordan").forEach { onNode(hasText(it) and isToggleable()).performClick() } },
    ) {
        CreateGroupModal("Weekend trip", "WT", null, false, null, {}, {}, {}, {})
    }
    over("groups", "group-invite", "default", "com.nyx.nyxchat.ui.components.GroupInviteModal", "An invitation to join a group.") {
        GroupInviteModal("Sam", "Design team", "group-1", false, null, {}, {}, {})
    }
    over("home", "chat-menu", "default", "com.nyx.nyxchat.ui.components.ChatMenuModal", "The actions of one chat: mute, pin, archive, search, media, delete.") {
        ChatMenuModal(conversation = chat, onDismiss = {})
    }
    over("home", "mute-sheet", "default", "com.nyx.nyxchat.ui.components.MuteSheet", "Choosing how long a chat stays silent.") {
        MuteSheet(onChoose = { _: MuteDuration -> }, onDismiss = {})
    }
    over("home", "delete-chat", "default", "com.nyx.nyxchat.ui.components.DeleteConfirmationModal", "Confirming that a chat is deleted.") {
        DeleteConfirmationModal(isVisible = true, itemType = DeleteConfirmationType.CHAT, onDeleteConfirmed = {}, onDismiss = {})
    }
    over("home", "new-chat-chooser", "default", "com.nyx.nyxchat.ui.chats.components.NewChatChooserContent", "The choice behind the new chat button: a chat, a group, a whistle or a note to self.") {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { NewChatChooserContent({}, {}, {}, {}) }
    }
    over("chat", "attach-sheet", "default", "com.nyx.nyxchat.ui.chat.components.AttachSheetContent", "What the composer's plus button offers: camera, photos, files.") {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { AttachSheetContent({}, {}, {}) }
    }
    over("settings", "lock-timeout", "default", "com.nyx.nyxchat.ui.settings.components.LockTimeoutModal", "Choosing how long the app may stay idle before it locks.") {
        LockTimeoutModal(AppLockTimeout.ONE_MINUTE, {}, {})
    }
    for (permission in listOf(AppPermission.Microphone, AppPermission.Camera)) {
        val microphone = permission == AppPermission.Microphone
        over("global", "permission-modal", permission.name.lowercase(), "com.nyx.nyxchat.ui.platform.MediaPermissionModal", "The system denied access to the ${permission.name.lowercase()}: the person is sent to the system settings.") {
            InfoModal(
                isVisible = true,
                title = stringResource(if (microphone) R.string.permission_microphone_denied_title else R.string.permission_camera_denied_title),
                message = stringResource(if (microphone) R.string.permission_microphone_denied_message else R.string.permission_camera_denied_message),
                primaryButtonText = stringResource(R.string.call_screen_permission_open),
                secondaryButtonText = stringResource(R.string.button_cancel),
                onPrimaryClick = {},
                onDismiss = {},
            )
        }
    }
    if (!PHONE) over("global", "paywall-notice", "linked-device", "com.nyx.nyxchat.desktop.PaywallNotice", "Shown when something asks for a paid plan: the subscription belongs to the main device.") {
        InfoModal(
            isVisible = true,
            title = stringResource(R.string.paywall_title),
            message = stringResource(R.string.paywall_reason_linked),
            primaryButtonText = stringResource(R.string.verify_link_ok),
            onPrimaryClick = {},
            onDismiss = {},
        )
    }
    over("global", "update-required", "sheet", "com.nyx.nyxchat.ui.update.UpdateRequiredSheet", "The server needs a newer build: update, or keep reading.") {
        UpdateRequiredSheet(isVisible = true, onUpdate = {}, onKeepReading = {})
    }
    over("global", "update-required", "read-only-banner", "com.nyx.nyxchat.ui.update.UpdateReadOnlyBanner", "The strip left behind when the person keeps reading an outdated build.") {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { UpdateReadOnlyBanner(onUpdate = {}) }
    }
    over("global", "subscription-ended", "banner", "com.nyx.nyxchat.ui.paywall.SubscriptionEndedBannerHost", "The quiet banner shown once a subscription has ended.") {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            WhistleBanner(
                message = stringResource(R.string.subscription_ended_banner),
                action = { WhistleBannerAction(label = stringResource(R.string.subscription_see_plans), onClick = {}) },
            )
        }
    }
    over("global", "in-app-notice", "error", "com.nyx.nyxchat.ui.inapp.NyxNotificationHost", "A short notice floating at the top of the window, here an error.", act = {
        component.inApp.error(R.string.settings_profile_picture_failed)
    }) { Box(Modifier.fillMaxSize()) { NyxNotificationHost(component.inApp, Modifier.align(Alignment.TopCenter)) } }
    over("global", "in-app-notice", "success", "com.nyx.nyxchat.ui.inapp.NyxNotificationHost", "A short notice floating at the top of the window, here a success.", act = {
        component.inApp.success(R.string.settings_name_saved)
    }) { Box(Modifier.fillMaxSize()) { NyxNotificationHost(component.inApp, Modifier.align(Alignment.TopCenter)) } }
    for (indicator in ConnectionIndicator.entries.filter { it != ConnectionIndicator.HIDDEN }) {
        over("global", "connection-strip", indicator.name.lowercase(), "com.nyx.nyxchat.ui.components.ConnectionStrip", "The strip at the top that says the connection to the server is ${indicator.name.lowercase().replace('_', ' ')}.") {
            Column(Modifier.padding(0.dp)) { ConnectionStrip(indicator, onOpenTorSettings = {}) }
        }
    }
    for ((state, banner) in listOf(
        "left-group" to Triple(false, false, true),
        "whistle-closed" to Triple(false, true, false),
        "whistle-pending" to Triple(true, false, false),
    )) {
        over("chat", "status-banner", state, "com.nyx.nyxchat.ui.chat.components.ChatStatusBanner", "The strip under the chat header that explains why the chat cannot be written to.") {
            ChatStatusBanner(isWhistlePending = banner.first, isWhistleClosed = banner.second, isGroupLeft = banner.third)
        }
    }
}
