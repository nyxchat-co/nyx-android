package com.nyx.nyxchat.domain.model

/**
 * Which palette the app is drawn in. Dark is the default: a fresh install is dark until a choice
 * is made, and the stored choice, System included, rules after that. The order here is the order the choice is shown in.
 */
enum class ThemeMode {
    /** Follows the phone's own dark or light setting. */
    SYSTEM,
    DARK,
    LIGHT,
    ;

    /** Whether this mode draws the dark palette when the phone itself is dark ([systemDark]) or not. */
    fun isDark(systemDark: Boolean): Boolean = when (this) {
        DARK -> true
        LIGHT -> false
        SYSTEM -> systemDark
    }

    companion object {
        val DEFAULT = DARK

        /**
         * The mode stored under [name], or null when it names none: a stored or restored value is
         * taken only when it is one of ours, never trusted to be.
         */
        fun fromName(name: String?): ThemeMode? = entries.firstOrNull { it.name == name }
    }
}
