package com.nyx.nyxchat.domain.auth

import android.util.Log
import com.nyx.nyxchat.testKeys
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * [KeyGate]: closed and empty until a PIN loads the keys and opens it, a refusal that is the same
 * typed exception and the same fixed log line in every build, and keys that are zeroed when the
 * gate closes. The log line is written at error level, which release builds keep, so these hold
 * under `testReleaseUnitTest` as well.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class KeyGateTest {

    private val gate = KeyGate()

    private fun gateLines() = ShadowLog.getLogsForTag("KeyGate")

    @Test
    fun `is closed and empty when the process starts`() {
        assertFalse(gate.isOpen)
        assertTrue(gate.isCleared)
    }

    @Test
    fun `opens and closes`() {
        gate.load(testKeys())
        gate.open()
        assertTrue(gate.isOpen)

        gate.close()
        assertFalse(gate.isOpen)
    }

    @Test
    fun `refuses to open with no keys loaded`() {
        val failure = assertThrows(IllegalStateException::class.java) { gate.open() }

        assertEquals("KeyGate opened with no keys", failure.message)
        assertFalse(gate.isOpen)
    }

    @Test
    fun `loading keys does not open the gate`() {
        gate.load(testKeys())

        assertFalse(gate.isOpen)
        assertFalse(gate.isCleared)
        assertThrows(KeyGateClosedException::class.java) { gate.dbPassphrase() }
    }

    @Test
    fun `opening twice is harmless`() {
        gate.load(testKeys())

        gate.open()
        gate.open()

        assertTrue(gate.isOpen)
    }

    @Test
    fun `hands out copies of the keys that the caller can zero without touching the gate's`() {
        // Given
        gate.load(testKeys())
        gate.open()

        // When
        val first = gate.dbPassphrase()
        first.fill(0)
        val second = gate.dbPassphrase()
        val seed = gate.naviaSeed()

        // Then
        assertNotSame(first, second)
        assertArrayEquals(testKeys().dbPassphrase(), second)
        assertArrayEquals(testKeys().naviaSeed(), seed)
    }

    @Test
    fun `counts a check at the site of each read, with no refusal while open`() {
        // Given
        gate.load(testKeys())
        gate.open()

        // When
        gate.dbPassphrase()
        gate.dbPassphrase()
        gate.naviaSeed()

        // Then
        assertEquals(2, gate.checkCount(KeyGate.Site.DATABASE_PASSPHRASE))
        assertEquals(1, gate.checkCount(KeyGate.Site.NAVIA_OPEN))
        assertEquals(0, gate.refusalCount())
        assertTrue(gateLines().isEmpty())
    }

    @Test
    fun `refuses while closed with an exception that names the site and nothing else`() {
        // When
        val refusal = assertThrows(KeyGateClosedException::class.java) {
            gate.requireOpen(KeyGate.Site.NAVIA_OPEN)
        }

        // Then
        assertEquals(KeyGate.Site.NAVIA_OPEN, refusal.site)
        assertEquals("Key gate closed: NAVIA_OPEN", refusal.message)
        assertTrue("a refusal is a RuntimeException, never an Error", refusal is RuntimeException)
    }

    @Test
    fun `counts checks and refusals per site`() {
        // Given - one site refused twice, another let through once
        repeat(2) { runCatching { gate.dbPassphrase() } }
        gate.load(testKeys())
        gate.open()
        gate.naviaSeed()

        // Then
        assertEquals(2, gate.checkCount(KeyGate.Site.DATABASE_PASSPHRASE))
        assertEquals(2, gate.refusalCount(KeyGate.Site.DATABASE_PASSPHRASE))
        assertEquals(1, gate.checkCount(KeyGate.Site.NAVIA_OPEN))
        assertEquals(0, gate.refusalCount(KeyGate.Site.NAVIA_OPEN))
        assertEquals(2, gate.refusalCount())
    }

    @Test
    fun `after close both getters refuse at their sites and the stored arrays are zero`() {
        // Given - keys the test holds by reference
        val keys = testKeys()
        gate.load(keys)
        gate.open()
        assertFalse(keys.isZero)

        // When
        gate.close()

        // Then
        assertTrue(keys.isZero)
        assertTrue(gate.isCleared)
        assertEquals(KeyGate.Site.DATABASE_PASSPHRASE, assertThrows(KeyGateClosedException::class.java) { gate.dbPassphrase() }.site)
        assertEquals(KeyGate.Site.NAVIA_OPEN, assertThrows(KeyGateClosedException::class.java) { gate.naviaSeed() }.site)
        assertEquals(1, gate.refusalCount(KeyGate.Site.DATABASE_PASSPHRASE))
        assertEquals(1, gate.refusalCount(KeyGate.Site.NAVIA_OPEN))
    }

    @Test
    fun `loading again replaces and zeroes the keys held before`() {
        // Given
        val first = testKeys()
        gate.load(first)

        // When
        gate.load(testKeys())

        // Then
        assertTrue(first.isZero)
        assertFalse(gate.isCleared)
    }

    @Test
    fun `reopens only after the keys are loaded again`() {
        // Given - a closed session
        gate.load(testKeys())
        gate.open()
        gate.close()

        // When / Then
        assertThrows(IllegalStateException::class.java) { gate.open() }
        gate.load(testKeys())
        gate.open()
        assertTrue(gate.isOpen)
    }

    @Test
    fun `logs each refusal as one fixed line at error level, in every build`() {
        // When
        runCatching { gate.requireOpen(KeyGate.Site.DATABASE_PASSPHRASE) }

        // Then - the site name only, at a level release builds keep
        val lines = gateLines()
        assertEquals(listOf(Log.ERROR to "Key gate closed - DATABASE_PASSPHRASE refused"), lines.map { it.type to it.msg })
    }
}
