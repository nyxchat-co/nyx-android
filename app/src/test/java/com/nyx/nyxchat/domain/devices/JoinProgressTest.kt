package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.backup.BackupWorkHold
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class JoinProgressTest {
    private val hold = BackupWorkHold()

    @Test
    fun `the session close waits from the pair until the join ends`() = runTest {
        val progress = JoinProgress(hold, backgroundScope)
        progress.set(JoinStep.SHOWING_CODE)
        assertFalse(hold.isActive.value)

        for (step in listOf(JoinStep.PAIRED, JoinStep.RECEIVING, JoinStep.IMPORTING, JoinStep.MINTING)) {
            progress.set(step)
            assertTrue(hold.isActive.value)
        }

        progress.set(JoinStep.DONE)
        assertFalse(hold.isActive.value)
    }

    @Test
    fun `a failed join lets the session close`() = runTest {
        val progress = JoinProgress(hold, backgroundScope)
        progress.set(JoinStep.PAIRED)
        progress.set(JoinStep.FAILED)

        assertFalse(hold.isActive.value)
    }

    @Test
    fun `a join whose main device went quiet fails and lets the session close`() = runTest {
        val progress = JoinProgress(hold, backgroundScope)
        progress.set(JoinStep.PAIRED)

        advanceTimeBy(LinkCodec.JOIN_STALL_SECONDS * 1000 + 1)

        assertEquals(JoinStep.FAILED, progress.step.value)
        assertFalse(hold.isActive.value)
    }

    @Test
    fun `a snapshot that keeps arriving is not cut off, and one that stops is`() = runTest {
        val progress = JoinProgress(hold, backgroundScope)
        repeat(10) {
            progress.set(JoinStep.RECEIVING)
            advanceTimeBy((LinkCodec.JOIN_STALL_SECONDS - 10) * 1000)
        }
        assertEquals(JoinStep.RECEIVING, progress.step.value)

        advanceTimeBy(20_000)

        assertEquals(JoinStep.FAILED, progress.step.value)
    }

    @Test
    fun `a code on show and a finished join have no clock`() = runTest {
        val progress = JoinProgress(hold, backgroundScope)
        progress.set(JoinStep.SHOWING_CODE)
        advanceTimeBy(LinkCodec.VALIDITY_SECONDS * 1000)
        assertEquals(JoinStep.SHOWING_CODE, progress.step.value)

        progress.set(JoinStep.DONE)
        advanceTimeBy(LinkCodec.JOIN_IMPORT_SECONDS * 2000)
        assertEquals(JoinStep.DONE, progress.step.value)
    }

    @Test
    fun `a join that has ended stays as it ended until a new code is shown`() = runTest {
        val progress = JoinProgress(hold, backgroundScope)
        progress.set(JoinStep.PAIRED)
        progress.set(JoinStep.FAILED)

        assertFalse(progress.set(JoinStep.MINTING))
        assertFalse(progress.set(JoinStep.DONE))
        assertEquals(JoinStep.FAILED, progress.step.value)
        assertFalse(hold.isActive.value)

        assertTrue(progress.set(JoinStep.SHOWING_CODE))
        assertEquals(JoinStep.SHOWING_CODE, progress.step.value)
    }

    @Test
    fun `the watchdog of an earlier step does not fail a later one`() = runTest {
        val progress = JoinProgress(hold, backgroundScope)
        progress.set(JoinStep.PAIRED)
        advanceTimeBy(LinkCodec.JOIN_STALL_SECONDS * 1000 - 1)
        progress.set(JoinStep.IMPORTING)

        advanceTimeBy(LinkCodec.JOIN_STALL_SECONDS * 1000)

        assertEquals(JoinStep.IMPORTING, progress.step.value)
    }
}
