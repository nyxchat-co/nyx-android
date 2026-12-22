package com.nyx.nyxchat.domain.appearance.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.repository.ThemeModeRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * The palette the user chose. The flow always holds a value, the stored choice from the moment the
 * preferences open, so the activity can read it before the first frame.
 */
class ObserveThemeModeUseCase @Inject constructor(
    private val themeModeRepository: ThemeModeRepository,
) : NoParamsSyncUseCase<StateFlow<ThemeMode>> {

    override operator fun invoke(): StateFlow<ThemeMode> = themeModeRepository.mode
}
