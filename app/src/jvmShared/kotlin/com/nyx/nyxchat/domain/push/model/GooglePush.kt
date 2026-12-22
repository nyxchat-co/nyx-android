package com.nyx.nyxchat.domain.push.model

/** What Google's push can do on this phone, which decides what the screens may say about notifications. */
enum class GooglePush {
    /** The build carries Firebase and Play services are usable, or only busy for a moment. */
    AVAILABLE,

    /** The build carries Firebase, but Play services are missing, invalid or disabled on this phone. */
    NO_PLAY_SERVICES,

    /** The build carries no Firebase configuration: the foss build, or a play build made without `google-services.json`. */
    ABSENT,
}
