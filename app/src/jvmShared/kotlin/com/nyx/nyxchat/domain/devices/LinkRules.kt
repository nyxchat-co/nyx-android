package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel

/** Why the main device does not link the device that showed a code. */
enum class LinkRefusal {
    /** This device is itself a linked one: only the main device links. */
    NOT_MAIN,

    /** Linked devices need a subscription; a free account runs on one device. */
    NO_SUBSCRIPTION,

    /** The new device runs below the account's privacy level. */
    LEVEL_BELOW,

    /** The account already has its main device and four linked ones. */
    LIMIT,

    /** The code belongs to a device that is already linked. */
    ALREADY_LINKED,
}

/** What the main device checks about a link code before it asks for the PIN (protocol 7.6). */
object LinkRules {

    /** An account is its main device and at most this many linked ones. */
    const val MAX_LINKED = DeviceFrames.MAX_LINKED

    /** The first rule [code] breaks, or null when the device may be linked. [linkedPeerDids] are the link DIDs of the devices already linked. */
    fun check(code: LinkCode, accountLevel: PrivacyLevel, isMain: Boolean, subscribed: Boolean, linkedPeerDids: List<String>): LinkRefusal? = when {
        !isMain -> LinkRefusal.NOT_MAIN
        !subscribed -> LinkRefusal.NO_SUBSCRIPTION
        code.level.ordinal < accountLevel.ordinal -> LinkRefusal.LEVEL_BELOW
        code.did in linkedPeerDids -> LinkRefusal.ALREADY_LINKED
        linkedPeerDids.size >= MAX_LINKED -> LinkRefusal.LIMIT
        else -> null
    }
}
