package com.nyx.nyxchat.data.repository

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupInviteResendLimiterTest {

    @Test
    fun `a resend is allowed once per contact and group each minute`() {
        // time, group, contact, allowed
        val steps = listOf(
            listOf(0L, "g1", "bob", true),
            listOf(30_000L, "g1", "bob", false),
            listOf(30_000L, "g1", "carol", true),
            listOf(30_000L, "g2", "bob", true),
            listOf(59_999L, "g1", "bob", false),
            listOf(60_000L, "g1", "bob", true),
            listOf(100_000L, "g1", "bob", false),
        )
        val limiter = GroupInviteResendLimiter()

        for ((time, group, contact, allowed) in steps) {
            assertEquals("$time $group $contact", allowed, limiter.tryAcquire(group as String, contact as String, time as Long))
        }
    }

    @Test
    fun `a resend that never left frees the window`() {
        val limiter = GroupInviteResendLimiter()
        limiter.tryAcquire("g1", "bob", 0L)

        limiter.release("g1", "bob")

        assertEquals(true, limiter.tryAcquire("g1", "bob", 1L))
    }
}
