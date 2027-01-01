package com.nyx.nyxchat.ui.setup

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.domain.appearance.usecase.ObserveThemeModeUseCase
import com.nyx.nyxchat.domain.appearance.usecase.SetThemeModeUseCase
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.repository.ThemeModeRepository
import com.nyx.nyxchat.ui.appearance.AppearanceViewModel
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class AppearanceWindowTest {
    @Test
    fun `Continue alone stores the look that is shown, which a link then leaves`() = runComposeUiTest {
        val stored = mutableListOf<ThemeMode>()
        val repository = object : ThemeModeRepository {
            override val mode = MutableStateFlow(ThemeMode.DEFAULT)

            override fun setMode(mode: ThemeMode) {
                stored += mode
            }
        }
        val viewModel = AppearanceViewModel(ObserveThemeModeUseCase(repository), SetThemeModeUseCase(repository))
        setContent { MyApplicationTheme { AppearanceWindow(NavigationHandlerImpl(), viewModel) } }

        onNodeWithText("Continue").performClick()

        assertEquals(listOf(ThemeMode.DARK), stored)
    }
}
