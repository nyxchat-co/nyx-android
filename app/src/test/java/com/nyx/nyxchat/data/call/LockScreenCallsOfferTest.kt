package com.nyx.nyxchat.data.call

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LockScreenCallsOfferTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val inCall = MutableStateFlow(false)
    private var doNotDisturb = false
    private var colorOs = true
    private var overlayGranted = false

    private fun newOffer(marker: File = File(folder.root, "offered")) = LockScreenCallsOffer(
        isColorOs = { colorOs },
        canDrawOverlays = { overlayGranted },
        doNotDisturb = { doNotDisturb },
        inCall = inCall,
        marker = marker,
    )

    @Test
    fun `should show the sheet once after the first missed call`() = runTest {
        // Given
        val offer = newOffer()

        // When
        offer.onMissedCall()
        val first = offer.visible.first()
        offer.shown()
        offer.dismiss()
        offer.onMissedCall()
        val again = offer.visible.first()
        val afterRestart = newOffer().also { it.onMissedCall() }.visible.first()

        // Then
        assertEquals(listOf(true, false, false), listOf(first, again, afterRestart))
    }

    @Test
    fun `should keep a pending offer across a process restart until it is dismissed`() = runTest {
        // Given - a missed call made the offer pending, and the process died before the sheet came up
        newOffer().onMissedCall()

        // When
        val restarted = newOffer()
        val afterRestart = restarted.visible.first()
        restarted.dismiss()
        val afterDismiss = newOffer().visible.first()

        // Then
        assertEquals(listOf(true, false), listOf(afterRestart, afterDismiss))
    }

    @Test
    fun `should show no sheet and not fail where nothing can be stored`() = runTest {
        // Given - a directory that cannot be made, as on a full disk
        val offer = newOffer(File(folder.newFile("not-a-directory"), "offered"))

        // When
        offer.onMissedCall()
        offer.onHiddenRing()
        offer.shown()

        // Then
        assertEquals(listOf(false, false), listOf(offer.visible.first(), offer.ringHidden.value))
    }

    @Test
    fun `should not show the sheet off ColorOS or with the permission granted`() = runTest {
        // Given
        colorOs = false
        val other = newOffer().also { it.onMissedCall() }
        colorOs = true
        overlayGranted = true
        val granted = newOffer().also { it.onMissedCall() }

        // Then
        assertFalse(other.visible.first())
        assertFalse(granted.visible.first())
    }

    @Test
    fun `should not show the sheet under Do Not Disturb or during a call`() = runTest {
        // Given
        val offer = newOffer()
        offer.onMissedCall()

        // When
        doNotDisturb = true
        val underDnd = offer.visible.first()
        doNotDisturb = false
        inCall.value = true
        val inACall = offer.visible.first()
        inCall.value = false

        // Then
        assertEquals(listOf(false, false), listOf(underDnd, inACall))
        assertTrue(offer.visible.first())
    }

    @Test
    fun `should name the switches once after a hidden ring, whatever became of the sheet for the permission`() = runTest {
        // Given - the first sheet has been and gone, and the permission is granted
        newOffer().also { it.onMissedCall() }.run {
            shown()
            dismiss()
        }
        overlayGranted = true

        // When - a ring was hidden, and the process died before the app was opened
        newOffer().onHiddenRing()
        val offer = newOffer()
        val due = offer.visible.first()
        offer.shown()
        val up = offer.visible.first()
        offer.dismiss()
        offer.onHiddenRing()
        val again = offer.visible.first()
        overlayGranted = false
        val restarted = newOffer().also {
            it.onHiddenRing()
            it.onMissedCall()
        }

        // Then
        assertEquals(listOf(true, true, false, false), listOf(due, up, again, restarted.visible.first()))
        assertTrue(restarted.ringHidden.value)
    }
}
