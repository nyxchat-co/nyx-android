package com.nyx.nyxchat.ui.settings

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsAutoLaunchRowTest {
    private data class Case(val onColorOs: Boolean, val deliveryMissing: Boolean, val level: PrivacyLevel, val shown: Boolean)

    @Test
    fun `should show the Auto launch row on ColorOS wherever a call can ring by push`() {
        listOf(
            Case(onColorOs = true, deliveryMissing = false, level = PrivacyLevel.STANDARD, shown = true),
            Case(onColorOs = true, deliveryMissing = false, level = PrivacyLevel.TOR, shown = true),
            Case(onColorOs = false, deliveryMissing = false, level = PrivacyLevel.STANDARD, shown = false),
            Case(onColorOs = true, deliveryMissing = true, level = PrivacyLevel.STANDARD, shown = false),
            Case(onColorOs = true, deliveryMissing = false, level = PrivacyLevel.MAXIMUM, shown = false),
        ).forEach { case ->
            val state = SettingsUiState(onColorOs = case.onColorOs, isClosedAppDeliveryMissing = case.deliveryMissing, privacyLevel = case.level)

            assertEquals("row for $case", case.shown, state.showAutoLaunchOffer)
        }
    }
}
