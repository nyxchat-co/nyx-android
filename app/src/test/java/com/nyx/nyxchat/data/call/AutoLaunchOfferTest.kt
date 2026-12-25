package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AutoLaunchOfferTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val inCall = MutableStateFlow(false)
    private val level = MutableStateFlow(PrivacyLevel.STANDARD)
    private var colorOs = true
    private var delivery = true

    private fun newOffer(marker: File = File(folder.root, "offered")) = AutoLaunchOffer(
        isColorOs = { colorOs },
        deliveryPossible = { delivery },
        privacyLevel = level,
        inCall = inCall,
        marker = marker,
    )

    @Test
    fun `should show the sheet once per install`() = runTest {
        // Given
        val offer = newOffer()

        // When
        val first = offer.visible.first()
        offer.shown()
        offer.dismiss()
        val afterDismiss = offer.visible.first()
        val afterRestart = newOffer().visible.first()

        // Then
        assertEquals(listOf(true, false, false), listOf(first, afterDismiss, afterRestart))
    }

    @Test
    fun `should keep the sheet up in this process until it is dismissed`() = runTest {
        // Given
        val offer = newOffer()

        // When
        offer.shown()

        // Then
        assertEquals(listOf(true, true), listOf(offer.visible.first(), offer.shownInProcess.value))
    }

    @Test
    fun `should show the sheet only where a call can ring by push`() = runTest {
        data class Case(val colorOs: Boolean, val delivery: Boolean, val level: PrivacyLevel, val inCall: Boolean, val shown: Boolean)
        listOf(
            Case(colorOs = true, delivery = true, level = PrivacyLevel.STANDARD, inCall = false, shown = true),
            Case(colorOs = true, delivery = true, level = PrivacyLevel.TOR, inCall = false, shown = true),
            Case(colorOs = false, delivery = true, level = PrivacyLevel.STANDARD, inCall = false, shown = false),
            Case(colorOs = true, delivery = false, level = PrivacyLevel.STANDARD, inCall = false, shown = false),
            Case(colorOs = true, delivery = true, level = PrivacyLevel.MAXIMUM, inCall = false, shown = false),
            Case(colorOs = true, delivery = true, level = PrivacyLevel.STANDARD, inCall = true, shown = false),
        ).forEach { case ->
            colorOs = case.colorOs
            delivery = case.delivery
            level.value = case.level
            inCall.value = case.inCall

            assertEquals("visible for $case", case.shown, newOffer(File(folder.newFolder(), "offered")).visible.first())
        }
    }
}
