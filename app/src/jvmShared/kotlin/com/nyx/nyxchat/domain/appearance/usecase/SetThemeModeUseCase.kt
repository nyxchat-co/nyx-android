package com.nyx.nyxchat.domain.appearance.usecase

import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.repository.ThemeModeRepository
import javax.inject.Inject

/** Stores the palette the user picked; the theme collecting the flow applies it at once. */
class SetThemeModeUseCase @Inject constructor(
    private val themeModeRepository: ThemeModeRepository,
) : SyncUseCase<ThemeMode, Unit> {

    override operator fun invoke(params: ThemeMode) = themeModeRepository.setMode(params)
}
