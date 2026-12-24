package com.nyx.nyxchat.data.pay.play

import com.nyx.nyxchat.domain.pay.FakeUiState
import com.nyx.nyxchat.domain.pay.HeldState
import com.nyx.nyxchat.domain.pay.IssueNow
import com.nyx.nyxchat.domain.pay.IssueResult
import com.nyx.nyxchat.domain.pay.PlanChoice
import com.nyx.nyxchat.domain.pay.PlayProducts
import com.nyx.nyxchat.domain.pay.basePlanOf
import com.nyx.nyxchat.domain.pay.held
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PurchaseUpdatesTest {
    private val scope = TestScope(UnconfinedTestDispatcher())
    private var issued = 0
    private var changed = 0
    private val ui = FakeUiState()
    private val updates = PurchaseUpdates(scope, IssueNow { issued++.let { IssueResult.ISSUED } }, ui) { changed++ }

    @Test
    fun `a completed purchase lets the engine issue and tells the screens`() {
        updates.onUpdate(ok = true, holdings = listOf(held("nyx")))

        assertEquals(1, issued)
        assertEquals(1, changed)
    }

    @Test
    fun `a pending purchase changes the screens and issues nothing`() {
        updates.onUpdate(ok = true, holdings = listOf(held("nyx", state = HeldState.PENDING)))

        assertEquals(0, issued)
        assertEquals(1, changed)
    }

    @Test
    fun `the base plan bought is remembered with the purchase it belongs to`() {
        updates.onUpdate(ok = true, holdings = listOf(held("nyx")))
        assertNull(ui.lastBasePlan)

        updates.opened = PlanChoice(PlayProducts.SOLO, "yearly", "offer", "24.99", "P1Y", freeTrial = false)
        updates.onUpdate(ok = true, holdings = listOf(held("nyx", token = "new")))

        assertEquals(basePlanOf("nyx", "yearly", "new"), ui.lastBasePlan)
    }

    @Test
    fun `only a completed family purchase of an account that never subscribed is its first`() {
        val family = PlanChoice(PlayProducts.FAMILY, "yearly", "offer", "39.99", "P1Y", freeTrial = false)
        updates.opened = family
        updates.onUpdate(ok = true, holdings = listOf(held(PlayProducts.FAMILY)))
        assertFalse(updates.boughtFirstFamily)

        updates.neverSubscribed = true
        updates.onUpdate(ok = true, holdings = listOf(held(PlayProducts.FAMILY, state = HeldState.PENDING)))
        assertFalse(updates.boughtFirstFamily)

        updates.onUpdate(ok = true, holdings = listOf(held(PlayProducts.FAMILY)))
        assertTrue(updates.boughtFirstFamily)
    }

    @Test
    fun `a billing error changes nothing`() {
        updates.onUpdate(ok = false, holdings = listOf(held("nyx")))

        assertEquals(0, issued)
        assertEquals(0, changed)
    }
}
