package com.nyx.nyxchat.domain.tor

/** The maximum anonymity mode as a plain switch, for code that decides at a call and cannot collect a flow. */
interface MaxAnonymityMode {
    fun isOn(): Boolean

    /** Whether a level is stored. Until then [isOn] reads true, so a caller that starts work because of it must check this too. */
    val isLevelChosen: Boolean
}
