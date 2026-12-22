package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.repository.ScreenSecurityRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** The screen security switch kept in [UserPreferences], one flow for the windows and for Settings. */
@Singleton
class ScreenSecurityRepositoryImpl @Inject constructor(
    private val userPreferences: UserPreferences,
) : ScreenSecurityRepository {
    override val enabled: StateFlow<Boolean> get() = userPreferences.screenSecurity

    override fun setEnabled(enabled: Boolean) = userPreferences.saveScreenSecurity(enabled)
}
