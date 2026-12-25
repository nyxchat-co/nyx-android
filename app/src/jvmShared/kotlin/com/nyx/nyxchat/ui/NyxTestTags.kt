package com.nyx.nyxchat.ui

import com.nyx.nyxchat.domain.model.ThemeMode

/**
 * Stable `Modifier.testTag` values for controls a UI test cannot address any other way.
 *
 * Only controls whose spoken label is localized (so `onNodeWithContentDescription` would have to
 * hard-code English) or whose glyph is ambiguous get a tag here. Everything else should be found
 * by its text or content description, which keeps the test honest about what a user perceives.
 */
object NyxTestTags {
    /** One of the three cards of the palette choice, onboarding and Settings alike. */
    fun themeCard(mode: ThemeMode) = "theme_card_${mode.name.lowercase()}"

    /** Floating action button that opens the new-conversation chooser on the Chats tab. */
    const val NEW_CONVERSATION_FAB = "fab_new_conversation"

    /** Floating action button that starts a new whistle on the Whistles tab. */
    const val NEW_WHISTLE_FAB = "fab_new_whistle"

    /** Send button in the chat composer. Only present while the draft is non-blank. */
    const val SEND_MESSAGE_FAB = "fab_send_message"

    /** Backspace key on the PIN keypad. */
    const val PIN_KEY_BACKSPACE = "pin_key_backspace"

    /** Fingerprint key on the login's PIN keypad, there only while the PIN comes first. */
    const val PIN_KEY_FINGERPRINT = "pin_key_fingerprint"

    /** Search field on the organisation directory. Its placeholder is localized. */
    const val ORG_DIRECTORY_SEARCH = "org_directory_search"

    /** The organisation list itself, for scroll assertions. */
    const val ORG_DIRECTORY_LIST = "org_directory_list"

    /** "Start a whistle" on the organisation detail screen. */
    const val ORG_DETAIL_START_WHISTLE = "org_detail_start_whistle"

    /** Multiline first-message field on the start-a-whistle form. */
    const val START_WHISTLE_MESSAGE = "start_whistle_message"

    /** Send button on the start-a-whistle form. */
    const val START_WHISTLE_SEND = "start_whistle_send"

    /** Digit key on the PIN keypad, e.g. `pin_key_7`. */
    fun pinKey(digit: String): String = "pin_key_$digit"
}
