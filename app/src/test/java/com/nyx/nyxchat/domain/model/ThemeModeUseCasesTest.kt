package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.domain.appearance.usecase.ObserveThemeModeUseCase
import com.nyx.nyxchat.domain.appearance.usecase.SetThemeModeUseCase
import com.nyx.nyxchat.domain.repository.ThemeModeRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeModeUseCasesTest {
    private val repository = object : ThemeModeRepository {
        private val state = MutableStateFlow(ThemeMode.DEFAULT)
        override val mode: StateFlow<ThemeMode> = state
        override fun setMode(mode: ThemeMode) {
            state.value = mode
        }
    }

    @Test
    fun `observing holds Dark before a choice, and follows the choice that is set`() {
        val observed = ObserveThemeModeUseCase(repository)()
        assertEquals(ThemeMode.DARK, observed.value)

        SetThemeModeUseCase(repository)(ThemeMode.LIGHT)

        assertEquals(ThemeMode.LIGHT, observed.value)
    }
}
