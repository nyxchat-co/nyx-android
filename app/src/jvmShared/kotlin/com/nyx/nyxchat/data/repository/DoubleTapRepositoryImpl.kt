package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.repository.DoubleTapRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** The double tap choice kept in [UserPreferences], one flow for the chat and for Settings. */
@Singleton
class DoubleTapRepositoryImpl @Inject constructor(
    private val userPreferences: UserPreferences,
) : DoubleTapRepository {
    override val choice: StateFlow<DoubleTapChoice> get() = userPreferences.doubleTap

    override fun setChoice(choice: DoubleTapChoice) = userPreferences.saveDoubleTap(choice)
}
