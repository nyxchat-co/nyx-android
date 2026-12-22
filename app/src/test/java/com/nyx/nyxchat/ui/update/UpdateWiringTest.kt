package com.nyx.nyxchat.ui.update

import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where the update screens, the clock banner and the read-only composer are wired in. Each is read
 * from the sources, since the composition that hosts them needs the whole Hilt graph: the hosts
 * ask Play and read the connection, so they stand only past the PIN.
 */
class UpdateWiringTest {

    private fun source(path: String) = LayerSources.blankComments(LayerSources.file("ui/$path").readText())

    @Test
    fun `the update host and the clock banner are composed only past onboarding`() {
        val navigation = source("Navigation.kt")

        assertTrue(navigation.contains("if (isPastOnboarding) ClockFaultBannerHost()"))
        assertTrue(navigation.contains("if (isPastOnboarding) UpdateRequiredHost()"))
    }

    @Test
    fun `nothing that runs before the PIN knows the update screens`() {
        for (path in listOf("AppContent.kt", "MainActivity.kt", "NavigationViewModel.kt")) {
            val text = source(path)
            assertFalse("$path names the update host", text.contains("UpdateRequiredHost") || text.contains("UpdateRequiredViewModel"))
            assertFalse("$path names the clock banner", text.contains("ClockFault"))
        }
    }

    @Test
    fun `the chat composer shows no update line`() {
        assertFalse(source("chat/ChatComposerBar.kt").contains("R.string.update_required_composer_line"))
    }

    @Test
    fun `the sheet is not dismissed by Back or a tap outside, and its way out is the read-only state`() {
        val host = source("update/UpdateRequiredHost.kt")
        val sheet = source("update/UpdateSurfaces.kt")

        assertTrue(sheet.contains("isDismissible = false"))
        assertTrue(sheet.contains("onSecondaryClick = onKeepReading"))
        assertTrue(host.contains("onKeepReading = viewModel::onKeepReading"))
        assertTrue(host.contains("rememberOpenUpdate(viewModel.channel)"))
    }

    @Test
    fun `Play's flow starts only while the activity is resumed`() {
        val host = source("update/UpdateRequiredHost.kt")

        assertTrue(host.contains("repeatOnLifecycle(Lifecycle.State.RESUMED)"))
    }

    @Test
    fun `the read-only strip is composed beside the update host, past onboarding`() {
        val navigation = source("Navigation.kt")

        assertTrue(navigation.contains("if (isPastOnboarding) UpdateReadOnlyBannerHost()"))
    }

    @Test
    fun `the app-wide bars are composed above the screens in Navigation and in no screen`() {
        assertTrue(source("Navigation.kt").contains("if (isPastOnboarding) FlexibleUpdateBannerHost()"))
        assertTrue(source("Navigation.kt").contains("LowSpaceBanner(onOpenStorage"))
        for (path in listOf("AppContent.kt", "MainActivity.kt", "NavigationViewModel.kt", "chats/ChatsScreen.kt", "chat/ChatScreen.kt", "calls/CallsScreen.kt", "whistles/WhistlesScreen.kt")) {
            val text = source(path)
            assertFalse("$path names the flexible update banner", text.contains("FlexibleUpdate"))
            assertFalse("$path names the low space banner", text.contains("LowSpaceBanner"))
        }
    }

    @Test
    fun `the thread search and the directory search keep the composer's two requests`() {
        val thread = source("chat/components/ChatSearchBar.kt")
        val directory = source("whistles/directory/OrgDirectoryScreen.kt")

        for (text in listOf(thread, directory)) {
            assertTrue(text.contains("ComposerKeyboard.searchKeyboardOptions()"))
            assertTrue(Regex("""NoPersonalizedLearning\s*\{""").containsMatchIn(text))
        }
    }
}
