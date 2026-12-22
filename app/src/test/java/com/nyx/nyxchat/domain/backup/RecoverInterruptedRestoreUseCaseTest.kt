package com.nyx.nyxchat.domain.backup

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class RecoverInterruptedRestoreUseCaseTest {
    private class FakeRecovery(var pending: Boolean, var failure: Exception? = null) : RestoreRecovery {
        var recoveries = 0

        override fun isPending() = pending

        override suspend fun recover() {
            recoveries++
            failure?.let { throw it }
        }
    }

    @Test
    fun `recovers when a restore is pending`() = runTest {
        val recovery = FakeRecovery(pending = true)

        RecoverInterruptedRestoreUseCase(recovery)()

        assertEquals(1, recovery.recoveries)
    }

    @Test
    fun `touches nothing when no restore is pending`() = runTest {
        val recovery = FakeRecovery(pending = false)

        RecoverInterruptedRestoreUseCase(recovery)()

        assertEquals(0, recovery.recoveries)
    }

    @Test
    fun `a recovery that fails never blocks the PIN or the unlock`() = runTest {
        val recovery = FakeRecovery(pending = true, failure = IllegalStateException("disk"))

        RecoverInterruptedRestoreUseCase(recovery)()

        assertEquals(1, recovery.recoveries)
    }
}
