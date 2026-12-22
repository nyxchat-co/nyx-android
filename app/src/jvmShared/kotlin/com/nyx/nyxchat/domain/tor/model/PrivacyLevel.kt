package com.nyx.nyxchat.domain.tor.model

/**
 * How much of the person's network trail Nyx hides, chosen in Settings, Privacy. It is the one stored
 * choice: whether all chats go through Tor, whether each contact gets a mailbox of its own, whether
 * Google or a push app may wake the phone and whether the closed app keeps the wake stream open are
 * all read from it, never kept beside it.
 */
enum class PrivacyLevel {
    /** A direct connection, Google's push where it works, else a push app, normal calls. */
    STANDARD,

    /** All traffic over Tor; a push app where one is installed, else Google's push. */
    TOR,

    /** Tor, a mailbox per contact and no push: the closed app is woken through the wake log. */
    MAXIMUM,
    ;

    /** All chats go through Tor ("Use Tor for all chats"). */
    val torForAll: Boolean get() = this != STANDARD

    /** Each new contact gets a mailbox of its own. */
    val maxAnonymity: Boolean get() = this == MAXIMUM

    /** Google or a push app may wake the phone. */
    val pushAllowed: Boolean get() = this != MAXIMUM
}
