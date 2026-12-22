package com.nyx.nyxchat.ui.call

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WarningConsentTest {

    @Test
    fun `a confirmation is good for one answer only`() {
        val consent = WarningConsent()
        assertFalse(consent.take())

        consent.give()

        assertTrue(consent.take())
        assertFalse("the next call that rings here asks again", consent.take())
    }
}
