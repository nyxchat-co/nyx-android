package com.nyx.nyxchat.ui.whistles.directory

import com.nyx.nyxchat.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

/**
 * How the detail screen reads the directory's verification method and date.
 *
 * The directory publishes both as free text (`docs/protocols/whistles.md`, "Signed directory"); these pin that the
 * screen turns them into a label and a calendar day, and hides anything it cannot read.
 */
class OrgVerificationTest {

    // verificationMethodOf

    @Test
    fun `should read manual in any case and padding`() {
        assertEquals(OrgVerificationMethod.MANUAL, verificationMethodOf("manual"))
        assertEquals(OrgVerificationMethod.MANUAL, verificationMethodOf(" MANUAL "))
    }

    @Test
    fun `should read both spellings of did web`() {
        assertEquals(OrgVerificationMethod.DID_WEB, verificationMethodOf("did:web"))
        assertEquals(OrgVerificationMethod.DID_WEB, verificationMethodOf("did_web"))
    }

    @Test
    fun `should map an unknown method onto the generic label`() {
        assertEquals(OrgVerificationMethod.OTHER, verificationMethodOf("notarised"))
    }

    @Test
    fun `should report no method when the directory published none`() {
        assertNull(verificationMethodOf(null))
        assertNull(verificationMethodOf(""))
        assertNull(verificationMethodOf("   "))
    }

    // labelRes

    @Test
    fun `should give every method its own label`() {
        assertEquals(
            R.string.whistles_directory_verification_manual,
            OrgVerificationMethod.MANUAL.labelRes(),
        )
        assertEquals(
            R.string.whistles_directory_verification_did_web,
            OrgVerificationMethod.DID_WEB.labelRes(),
        )
        assertEquals(
            R.string.whistles_directory_verification_other,
            OrgVerificationMethod.OTHER.labelRes(),
        )

        val labels = OrgVerificationMethod.entries.map { it.labelRes() }
        assertEquals(OrgVerificationMethod.entries.size, labels.toSet().size)
    }

    // parseVerificationDate

    @Test
    fun `should hide a missing or unreadable date`() {
        assertNull(parseVerificationDate("yesterday"))
        assertNull(parseVerificationDate(""))
        assertNull(parseVerificationDate(null))
    }

    // formatVerificationDate

    @Test
    fun `should format the day as a localized medium date without a time`() {
        val day = LocalDate.of(2026, 8, 23)

        assertEquals("Aug 23, 2026", formatVerificationDate(day, Locale.US))
        assertEquals("23.08.2026", formatVerificationDate(day, Locale.GERMANY))
    }

    @Test
    fun `should read a published date as the calendar day it names`() {
        mapOf(
            "2026-08-23T00:00:00Z" to LocalDate.of(2026, 8, 23),
            "2026-08-23T00:00:00.123Z" to LocalDate.of(2026, 8, 23),
            // 23:30 at -05:00 is already the next day in UTC; the published day is what shows.
            "2026-08-01T23:30:00-05:00" to LocalDate.of(2026, 8, 1),
            "2026-07-14" to LocalDate.of(2026, 7, 14),
        ).forEach { (text, day) -> assertEquals(text, day, parseVerificationDate(text)) }
    }
}
