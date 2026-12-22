package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.repository.ThemeModeRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** The theme choice kept in [UserPreferences], whose own flow is what a backup restore moves too. */
@Singleton
class ThemeModeRepositoryImpl @Inject constructor(
    private val userPreferences: UserPreferences,
) : ThemeModeRepository {
    override val mode: StateFlow<ThemeMode> get() = userPreferences.themeMode

    override fun setMode(mode: ThemeMode) = userPreferences.saveThemeMode(mode)
}
