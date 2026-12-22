package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.domain.chat.ReactionRules

/** What a double tap on a message bubble does. The order here is the order the choice is shown in. */
enum class DoubleTapKind {
    /** Sets, replaces or takes back our reaction with the chosen emoji. */
    REACT,

    /** Starts a reply to the message. */
    REPLY,

    /** Edits the message, when it is ours and may be edited. */
    EDIT,

    /** Nothing: the tap is left to the bubble. */
    OFF,
    ;

    companion object {
        /** The kind stored under [name], or null when it names none: a stored value is taken only when it is one of ours. */
        fun fromName(name: String?): DoubleTapKind? = entries.firstOrNull { it.name == name }
    }
}

/**
 * The double tap setting of this phone: what it does, and for [DoubleTapKind.REACT] with which
 * emoji, one of [ReactionRules.QUICK_EMOJI].
 */
data class DoubleTapChoice(
    val kind: DoubleTapKind = DoubleTapKind.REACT,
    val emoji: String = ReactionRules.QUICK_REACTION,
) {
    companion object {
        val DEFAULT = DoubleTapChoice()
    }
}
