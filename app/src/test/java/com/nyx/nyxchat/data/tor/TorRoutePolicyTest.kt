package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [TorRoutePolicy]: the ladder for a choice, a memory and a reason, and what a Ready teaches. */
class TorRoutePolicyTest {

    private val store = TorBridgeStore(InMemoryAutoDownloadPreferences())
    private val policy = TorRoutePolicy(store)
    private val webtunnel = TorBridgeSetting.Webtunnel.parse(OnionFixtures.WEBTUNNEL_LINE)
    private val none = TorBridgeSetting.None
    private val snowflake = TorBridgeSetting.Snowflake

    @Test
    fun `the ladder by choice, memory and reason`() {
        val automatic = TorBridgeChoice()
        val withLines = TorBridgeChoice(webtunnel = webtunnel)
        val unreadable = TorBridgeChoice(unreadableLines = true)
        data class Row(val choice: TorBridgeChoice, val memory: Boolean, val trigger: RouteTrigger, val expected: List<TorBridgeSetting>)
        listOf(
            Row(automatic, false, RouteTrigger.START, listOf(none, snowflake)),
            Row(automatic, true, RouteTrigger.START, listOf(snowflake, none)),
            Row(automatic, true, RouteTrigger.ROUND, listOf(snowflake, none)),
            Row(automatic, true, RouteTrigger.COLD_START, listOf(none, snowflake)),
            Row(withLines, false, RouteTrigger.WAKE_ONLY, listOf(webtunnel)),
            Row(withLines, true, RouteTrigger.WAKE_ONLY, listOf(webtunnel)),
            Row(withLines, true, RouteTrigger.COLD_START, listOf(webtunnel)),
            Row(withLines, false, RouteTrigger.NETWORK_CHANGED, listOf(webtunnel)),
            Row(withLines, true, RouteTrigger.ROUND, listOf(webtunnel)),
            Row(unreadable, true, RouteTrigger.COLD_START, listOf(TorBridgeSetting.Unreadable)),
            Row(unreadable, false, RouteTrigger.START, listOf(TorBridgeSetting.Unreadable)),
        ).forEach { row ->
            store.rememberBridgeNeeded(row.memory)
            assertEquals("$row", row.expected, policy.ladder(row.choice, row.trigger))
        }
    }

    @Test
    fun `what a Ready teaches`() {
        // a bridge that worked after direct was blocked is remembered
        policy.onReady(snowflake, directBlocked = true)
        assertTrue(store.bridgeNeeded())
        // a bridge that worked with no direct attempt changes nothing
        policy.onReady(snowflake, directBlocked = false)
        assertTrue(store.bridgeNeeded())
        // direct that worked clears it
        policy.onReady(none, directBlocked = false)
        assertFalse(store.bridgeNeeded())
    }
}
