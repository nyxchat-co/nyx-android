package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.ThemeMode
import kotlinx.coroutines.flow.StateFlow

/**
 * The user's choice of palette. Read synchronously ([mode] holds a value from the first read), so
 * the first frame is drawn in the right palette, and applied at once: a change reaches every
 * collector without the activity being recreated.
 */
interface ThemeModeRepository {
    /** The current choice; [ThemeMode.DEFAULT] until the user makes one. */
    val mode: StateFlow<ThemeMode>

    /** Stores [mode] and applies it. */
    fun setMode(mode: ThemeMode)
}
