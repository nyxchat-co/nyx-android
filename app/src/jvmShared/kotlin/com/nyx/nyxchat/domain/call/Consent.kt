package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.AnswerIntent

/**
 * What the person has said for one ring. One object per ring: the push ring or the call owns it, and it moves with the ring, never as
 * a copy. Changed under [CallManager]'s lock only.
 */
internal class Consent {
    var intent = AnswerIntent.NONE

    /** The app PIN was entered for this ring, so `CallActivity` may name the call over the keyguard. */
    var pinUnlocked = false

    /** The person confirmed the IP warning for this ring before it was answered. A group call's ring reads it outside the lock. */
    @Volatile
    var addressConfirmed = false

    /** Answer was tapped, and the call is not answered yet. */
    val answered: Boolean get() = intent != AnswerIntent.NONE

    fun pinEntered() {
        pinUnlocked = true
        if (intent == AnswerIntent.AWAITING_PIN) intent = AnswerIntent.ANSWERING
    }

    /** What was said was about another ring, so this one asks again. The PIN that was entered stays. */
    fun withdraw() {
        intent = AnswerIntent.NONE
        addressConfirmed = false
    }

    /** A lock, a keyguard or a closed session. An Answer that still waits for the PIN has been given nothing yet, so only the [appLock] drops it. */
    fun takeBack(appLock: Boolean) {
        pinUnlocked = false
        addressConfirmed = false
        if (appLock || intent != AnswerIntent.AWAITING_PIN) intent = AnswerIntent.NONE
    }
}
