package com.nyx.nyxchat.data.transfer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class AttemptBudgetTest {
    private val flooder = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7))
    private val phone = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 8))

    @Test
    fun `one source spending its budget does not spend another's`() {
        val budget = AttemptBudget(perSource = 3)

        repeat(3) { budget.charge(flooder) }

        assertTrue(budget.isSpent(flooder))
        assertFalse(budget.isSpent(phone))
    }

    @Test
    fun `a source is spent only at its budget`() {
        val budget = AttemptBudget(perSource = 3)

        repeat(2) { budget.charge(flooder) }

        assertFalse(budget.isSpent(flooder))
    }
}
