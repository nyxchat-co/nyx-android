package com.nyx.nyxchat.ui.appearance

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.navigation.NavOptionsBuilder
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.appearance.usecase.ObserveThemeModeUseCase
import com.nyx.nyxchat.domain.appearance.usecase.SetThemeModeUseCase
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.repository.ThemeModeRepository
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationEvent
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The setup step after the PIN, and the same choice made in Settings. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AppearanceSetupScreenTest {
    private val repository = FakeThemeModeRepository()
    private val navigation = RecordingNavigationHandler()
    private val viewModel = AppearanceViewModel(ObserveThemeModeUseCase(repository), SetThemeModeUseCase(repository))

    @Test
    fun `Dark is preselected, and Continue alone keeps it and goes on to biometrics`() {
        host().use { host ->
            assertEquals(true, host.nodeWithText("Dark").config.getOrNull(SemanticsProperties.Selected))

            host.click(host.nodeWithText("Continue"))

            assertEquals(ThemeMode.DARK, repository.mode.value)
            assertEquals(listOf(Destinations.BIOMETRICS), navigation.routes)
        }
    }

    @Test
    fun `a card applies its mode at once, before Continue`() {
        host().use { host ->
            host.click(host.nodeWithText("Light"))

            assertEquals(ThemeMode.LIGHT, repository.mode.value)
            assertEquals(emptyList<String>(), navigation.routes)
            assertEquals(true, host.nodeWithText("Light").config.getOrNull(SemanticsProperties.Selected))
            assertEquals(false, host.nodeWithText("Dark").config.getOrNull(SemanticsProperties.Selected))
        }
    }

    @Test
    fun `Settings reads and writes the same choice`() {
        repository.setMode(ThemeMode.LIGHT)
        ComposeSemanticsHost {
            MyApplicationTheme { AppearanceSettingsRow(viewModel = viewModel) }
        }.use { host ->
            assertEquals(true, host.nodeWithText("Light").config.getOrNull(SemanticsProperties.Selected))

            host.click(host.nodeWithText("Dark"))

            assertEquals(ThemeMode.DARK, repository.mode.value)
        }
    }

    private fun host() = ComposeSemanticsHost {
        MyApplicationTheme { AppearanceSetupScreen(navigationHandler = navigation, viewModel = viewModel) }
    }

    private class FakeThemeModeRepository : ThemeModeRepository {
        private val state = MutableStateFlow(ThemeMode.DEFAULT)
        override val mode: StateFlow<ThemeMode> = state
        override fun setMode(mode: ThemeMode) {
            state.value = mode
        }
    }

    private class RecordingNavigationHandler : NavigationHandler {
        val routes = mutableListOf<String>()
        override val navigationEvents: Flow<NavigationEvent> = emptyFlow()
        override fun navigate(route: String, builder: NavOptionsBuilder.() -> Unit) {
            routes += route
        }
        override fun navigateUp() = Unit
        override fun popUpTo(route: String, inclusive: Boolean) = Unit
        override fun navigateAndClearStack(route: String) = Unit
        override fun returnToChat(route: String, leaving: String) = Unit
    }
}
