package com.nyx.nyxchat.ui

import com.nyx.nyxchat.domain.pay.PaywallReason

// Screen destinations
object Destinations {
    const val WELCOME = "welcome"
    const val CLEAR_APP_DATA = "clear_app_data"
    const val PIN_CODE_SET_UP = "pin_code_set_up"

    /** Onboarding, after the PIN: the first choice of a privacy level. */
    const val PRIVACY_LEVEL_SETUP = "privacy_level_setup"

    /** Onboarding, after the privacy level: Dark, Light or System. */
    const val APPEARANCE_SETUP = "appearance_setup"
    const val BIOMETRICS = "biometrics"
    const val ABOUT_YOU = "about_you"
    const val LOGIN = "login"
    const val HOME = "home"

    /** The subscription plans; opened by the gates, the notice of a chat that waits for a subscription and Settings. */
    const val PAYWALL = "paywall"
    const val SETUP_SUBSCRIPTION = "setup_subscription"

    /** Settings -> Subscription -> Family codes. Reached only from an unlocked session. */
    const val FAMILY_SLOTS = "family_slots"
    const val CHAT = "chat"
    const val NEW_CONTACT = "new_contact"
    const val GROUP_MEMBERS = "group_members"

    /** Whistles: the signed organisation directory a source picks from. */
    const val ORG_DIRECTORY = "org_directory"

    /** Whistles: everything the directory publishes about one organisation. */
    const val ORG_DETAIL = "org_detail"

    /** Whistles: the anonymity notice and the first message. */
    const val START_WHISTLE = "start_whistle"

    /** Settings -> Security -> Change PIN. Reached only from an unlocked session. */
    const val CHANGE_PIN = "change_pin"

    /** Settings -> Security -> Duress PIN. Reached only from an unlocked session. */
    const val DURESS_PIN = "duress_pin"

    /** Settings -> Security -> Presence check. Reached only from an unlocked session. */
    const val PRESENCE_CHECK = "presence_check"

    /** Settings -> Delete account. Reached only from an unlocked session. */
    const val DELETE_ACCOUNT = "delete_account"

    /** Settings -> Security -> Secret code. Reached only from an unlocked session. */
    const val HIDDEN_CODE = "hidden_code"

    /** The hidden chats, opened from the chat-list search by the secret code. Shown only while the code has revealed them. */
    const val HIDDEN_CHATS = "hidden_chats"

    /** The archived chats, or the archived whistles, opened from the row at the bottom of their list. */
    const val ARCHIVED_CHATS = "archived_chats"

    /** Settings -> Advanced -> Tor, also reached from the "Connection settings" action of a whistle chat that waits for Tor. */
    const val TOR_SETTINGS = "tor_settings"

    /** Settings -> Privacy -> Privacy level -> Advanced: the webtunnel bridge lines and Reset Tor. */
    const val TOR_ADVANCED = "tor_advanced"

    /** Settings -> About -> Licences: the third-party notices. */
    const val LICENCES = "licences"

    /** An image or a video of a chat, full screen (`docs/protocols/attachments.md`, "On the device"). */
    const val ATTACHMENT_VIEWER = "attachment_viewer"

    /** A conversation's media, links and files, opened from its chat menu. */
    const val CONVERSATION_MEDIA = "conversation_media"

    /** Settings -> Backup and transfer -> Create backup file. */
    const val BACKUP_CREATE = "backup_create"

    /** Settings -> Storage. */
    const val STORAGE = "storage"

    /** Settings -> Storage -> one chat. */
    const val STORAGE_CHAT = "storage_chat"

    /** The calls with one contact, opened from a row of the Calls tab. */
    const val CALL_INFO = "call_info"

    /** Settings -> Backup and transfer -> Transfer to a new phone (the old phone's side). */
    const val TRANSFER_SEND = "transfer_send"

    /** Onboarding, after the PIN: restore from a backup file. */
    const val RESTORE_FILE = "restore_file"

    /** Onboarding, after the PIN: receive a transfer from the old phone. */
    const val RESTORE_TRANSFER = "restore_transfer"

    /** Onboarding, after the PIN: join another device's account as a linked device. */
    const val LINK_JOIN = "link_join"

    /** Settings -> Linked devices (the main device's side). */
    const val LINKED_DEVICES = "linked_devices"

    /** "Share to": the conversations a share from another app can go into (`docs/protocols/attachments.md`, "On the device"). */
    const val SHARE_TARGET = "share_target"

    // Navigation routes with parameters
    fun chatRoute(conversationId: String) = "$CHAT/$conversationId"

    fun archivedChatsRoute(whistles: Boolean) = "$ARCHIVED_CHATS/$whistles"

    /**
     * The viewer of one attachment item, addressed by its conversation and its local item id. The
     * conversation is what the viewer observes; the item is the one it shows.
     */
    fun storageChatRoute(conversationId: String) = "$STORAGE_CHAT/$conversationId"

    fun callInfoRoute(conversationId: String) = "$CALL_INFO/$conversationId"

    /** [fromChat] is whether the viewer opens from the conversation itself, where "Show in chat" would only go back to it. */
    fun attachmentViewerRoute(conversationId: String, attachmentId: String, fromChat: Boolean) = "$ATTACHMENT_VIEWER/$conversationId/$attachmentId?fromChat=$fromChat"

    /** The media, links and files of one conversation, addressed by its id. */
    fun conversationMediaRoute(conversationId: String) = "$CONVERSATION_MEDIA/$conversationId"

    /**
     * Navigate to chat and scroll to a specific message (from search results)
     */
    fun chatRouteWithMessage(conversationId: String, messageId: String) = "$CHAT/$conversationId?messageId=$messageId"

    /**
     * Member picker for a group. The group id doubles as the group conversation id. With [sameMembersAs], another group, our
     * contacts among its members are picked already.
     */
    fun groupMembersRoute(groupId: String, sameMembersAs: String? = null) = "$GROUP_MEMBERS/$groupId" + sameMembersAs?.let { "?$SAME_MEMBERS_ARG=$it" }.orEmpty()

    /** One organisation from the signed directory, addressed by its directory id. */
    fun orgDetailRoute(orgId: String) = "$ORG_DETAIL/$orgId"

    /** The form that opens a whistle to the organisation with this directory id. */
    fun startWhistleRoute(orgId: String) = "$START_WHISTLE/$orgId"

    /** The paywall, over whatever screen asked for it; [reason] picks its first line. */
    fun paywallRoute(reason: PaywallReason) = "$PAYWALL/${reason.name}"

    const val CHAT_ROUTE_WITH_MESSAGE = "$CHAT/{conversationId}?messageId={messageId}"
    const val ARCHIVED_CHATS_ROUTE = "$ARCHIVED_CHATS/{whistles}"
    const val SAME_MEMBERS_ARG = "sameMembersAs"
    const val GROUP_MEMBERS_ROUTE = "$GROUP_MEMBERS/{groupId}?$SAME_MEMBERS_ARG={$SAME_MEMBERS_ARG}"
    const val PAYWALL_REASON_ARG = "reason"
    const val PAYWALL_ROUTE = "$PAYWALL/{$PAYWALL_REASON_ARG}"
    const val ORG_DETAIL_ROUTE = "$ORG_DETAIL/{orgId}"
    const val START_WHISTLE_ROUTE = "$START_WHISTLE/{orgId}"
    const val ATTACHMENT_VIEWER_ROUTE = "$ATTACHMENT_VIEWER/{conversationId}/{attachmentId}?fromChat={fromChat}"
    const val STORAGE_CHAT_ROUTE = "$STORAGE_CHAT/{conversationId}"
    const val CALL_INFO_ROUTE = "$CALL_INFO/{conversationId}"
    const val CONVERSATION_MEDIA_ROUTE = "$CONVERSATION_MEDIA/{conversationId}"
}
