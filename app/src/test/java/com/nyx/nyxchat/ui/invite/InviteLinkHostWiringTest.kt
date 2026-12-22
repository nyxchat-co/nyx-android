package com.nyx.nyxchat.ui.invite

import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where the invite link confirmation is mounted. Read from the sources, since the composition that
 * hosts it needs the whole Hilt graph: one host past the PIN, over every route, and no navigation
 * for a link.
 */
class InviteLinkHostWiringTest {

    private fun source(path: String) = LayerSources.blankComments(LayerSources.file("ui/$path").readText())

    @Test
    fun `the host stands once, past onboarding, outside the nav graph so it covers every route`() {
        val navigation = source("Navigation.kt")

        assertEquals(1, Regex("InviteLinkHost\\(").findAll(navigation).count())
        assertTrue(navigation.contains("if (isPastOnboarding) InviteLinkHost()"))
    }

    @Test
    fun `a link opens no screen and no tab`() {
        assertFalse(source("Navigation.kt").contains("pendingInvite"))
        assertFalse(source("newcontact/NewContactViewModel.kt").contains("PendingInviteStore"))
    }

    @Test
    fun `the scan tab shows no confirmation of its own`() {
        val section = source("qrscan/QrScanSection.kt")

        assertFalse(section.contains("InviteLinkConfirmationModal"))
        assertFalse(section.contains("showQrScanInviteModal"))
    }
}
