package com.nyx.nyxchat.data.diag

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.navia_core.DiagCode

class CrashSlotTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val before = Thread.getDefaultUncaughtExceptionHandler()
    private val reached = mutableListOf<Throwable>()
    private val file by lazy { folder.root.resolve("diag/crash") }

    @Before
    fun recordWhatIsPassedOn() {
        Thread.setDefaultUncaughtExceptionHandler { _, failure -> reached += failure }
    }

    @After
    fun restoreTheHandler() {
        Thread.setDefaultUncaughtExceptionHandler(before)
    }

    private fun crash(failure: Throwable) {
        CrashSlot(file).install()
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), failure)
    }

    private fun thrown() = IllegalStateException("did:peer:2.secret")

    @Test
    fun `the handler writes the slot and then hands the crash to the one before it`() {
        val failure = IllegalStateException("did:peer:2.secret")

        crash(failure)

        assertEquals(listOf<Throwable>(failure), reached)
        assertTrue(file.isFile)
    }

    @Test
    fun `the slot holds the kind and frames of our own and the platform's code, never the message`() {
        crash(thrown())

        val written = file.readText()
        val record = CrashSlot(file).take()!!

        assertEquals(DiagCode.CRASH_JVM, record.code)
        assertEquals("java.lang.IllegalStateException:0", record.frames.first())
        assertTrue(record.frames.any { it.startsWith("com.nyx.nyxchat.data.diag.CrashSlotTest.") })
        assertTrue(record.frames.size <= 24)
        assertFalse(written.contains("secret"))
    }

    @Test
    fun `an out of memory crash is its own code, and taking the slot empties it`() {
        crash(OutOfMemoryError())

        val slot = CrashSlot(file)

        assertEquals(DiagCode.CRASH_OOM, slot.take()!!.code)
        assertNull(slot.take())
        assertFalse(file.exists())
    }
}
