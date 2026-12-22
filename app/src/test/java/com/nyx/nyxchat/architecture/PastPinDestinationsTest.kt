package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A screen past the PIN is a `pastPin` destination, so a back stack restored after the lock draws
 * none of it. Only the way in, up to the login screen, is a plain `composable`.
 */
class PastPinDestinationsTest {

    @Test
    fun `only the screens up to the PIN are plain destinations`() {
        val plain = LayerSources.sources("ui")
            .flatMap { PLAIN.findAll(LayerSources.blankComments(it.readText())).map { match -> match.groupValues[1] }.toList() }
            .toSet()

        assertEquals(UP_TO_THE_PIN, plain)
    }

    @Test
    fun `the app-wide modals, which name people, are drawn past the PIN only`() {
        val navigation = LayerSources.sources("ui").single { it.name == "Navigation.kt" }.readText()
        val drawn = LayerSources.blankComments(navigation).lines().filter { "GlobalModals(" in it && "fun " !in it }.map { it.trim() }

        assertEquals(listOf("if (isPastOnboarding) GlobalModals(globalModalManager, modalHazeState, showGroupInviteModal)"), drawn)
    }

    private companion object {
        val PLAIN = Regex("""\bcomposable\(\s*(?:route = )?Destinations\.(\w+)""")
        val UP_TO_THE_PIN = setOf(
            "WELCOME", "CLEAR_APP_DATA", "PIN_CODE_SET_UP", "PRIVACY_LEVEL_SETUP", "APPEARANCE_SETUP", "BIOMETRICS",
            "ABOUT_YOU", "RESTORE_FILE", "RESTORE_TRANSFER", "LINK_JOIN", "LOGIN",
        )
    }
}
