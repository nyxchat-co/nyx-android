package com.nyx.nyxchat.data.security

import android.content.Intent
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The receiver acts on a clock fix, and the manifest delivers the same broadcasts the receiver accepts. */
class PresenceReceiverTest {
    private val expected = listOf(
        Intent.ACTION_BOOT_COMPLETED,
        Intent.ACTION_MY_PACKAGE_REPLACED,
        Intent.ACTION_TIME_CHANGED,
        Intent.ACTION_TIMEZONE_CHANGED,
    )

    @Test
    fun `the receiver accepts a set clock and a changed zone`() {
        assertTrue(PresenceReceiver.ACTIONS.containsAll(expected))
        assertTrue(PresenceReceiver.ACTION_ALARM in PresenceReceiver.ACTIONS)
    }

    @Test
    fun `the manifest filter lists every system action the receiver accepts`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val block = manifest.substringAfter("android:name=\".data.security.PresenceReceiver\"").substringBefore("</receiver>")

        expected.forEach { assertTrue("$it is in the manifest filter", "\"$it\"" in block) }
    }
}
