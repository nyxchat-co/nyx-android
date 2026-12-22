package com.nyx.nyxchat.ui.appearance

import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.domain.appearance.usecase.ObserveThemeModeUseCase
import com.nyx.nyxchat.domain.appearance.usecase.SetThemeModeUseCase
import com.nyx.nyxchat.domain.model.ThemeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * The choice of palette, for the setup step and for Settings. A selection is stored and applied at
 * once, through [SetThemeModeUseCase], whose flow the activity's theme collects: nothing here
 * restarts anything.
 */
@HiltViewModel
class AppearanceViewModel @Inject constructor(
    observeThemeMode: ObserveThemeModeUseCase,
    private val setThemeMode: SetThemeModeUseCase,
) : ViewModel() {
    val mode: StateFlow<ThemeMode> = observeThemeMode()

    fun select(mode: ThemeMode) = setThemeMode(mode)
}
