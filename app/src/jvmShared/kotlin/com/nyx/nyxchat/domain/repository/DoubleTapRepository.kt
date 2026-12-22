package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.DoubleTapChoice
import kotlinx.coroutines.flow.StateFlow

/** The double tap setting of this phone: kept locally, never sent anywhere and not part of a backup. */
interface DoubleTapRepository {
    /** The current choice; [DoubleTapChoice.DEFAULT] (react with the heart) until the user makes one. */
    val choice: StateFlow<DoubleTapChoice>

    fun setChoice(choice: DoubleTapChoice)
}
