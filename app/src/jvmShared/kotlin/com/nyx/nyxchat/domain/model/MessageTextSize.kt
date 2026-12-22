package com.nyx.nyxchat.domain.model

/**
 * How large the text of the message bubbles and the composer is drawn, as a multiplier on the size
 * they have always had. The order here is the order the choice is shown in.
 */
enum class MessageTextSize(val scale: Float) {
    SMALL(0.88f),
    NORMAL(1f),
    LARGE(1.15f),
    EXTRA_LARGE(1.3f),
    ;

    companion object {
        val DEFAULT = NORMAL

        /** The size stored under [name], or null when it names none: a stored value is taken only when it is one of ours. */
        fun fromName(name: String?): MessageTextSize? = entries.firstOrNull { it.name == name }
    }
}
