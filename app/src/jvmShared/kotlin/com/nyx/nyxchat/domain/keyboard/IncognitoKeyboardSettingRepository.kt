package com.nyx.nyxchat.domain.keyboard

/**
 * Whether the composer of an ordinary chat, a direct or a group one, asks the keyboard to keep what
 * is typed out of its personalised learning and not to autocorrect it. One setting for the whole
 * app, off by default. A whistle composer asks for both always, whatever this says.
 *
 * Synchronous on purpose, as the other preference-backed settings are: a single flag already in
 * memory, read when a chat opens and written from a tap.
 */
interface IncognitoKeyboardSettingRepository {
    /** Whether the keyboard is asked to be incognito in an ordinary chat; false until the user turns it on. */
    fun isEnabled(): Boolean

    fun setEnabled(enabled: Boolean)
}
