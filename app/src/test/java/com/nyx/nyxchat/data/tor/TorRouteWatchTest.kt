package com.nyx.nyxchat.data.tor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [TorRouteWatch]: when one attempt on one route is judged blocked. Time is fed in by hand: one tick, one second. */
class TorRouteWatchTest {

    private val webtunnel = TorBridgeSetting.Webtunnel.parse(OnionFixtures.WEBTUNNEL_LINE)

    private fun TorRouteWatch.seconds(count: Int, online: Boolean = true, asleep: Boolean = false) = repeat(count) { tick(1_000, online, asleep) }

    @Test
    fun `no progress blocks a route after its own limit, doubled by patience`() {
        // route, patience, seconds that are not yet enough, seconds that are
        listOf(
            listOf(TorBridgeSetting.None, 1, 39, 40),
            listOf(webtunnel, 1, 74, 75),
            listOf(TorBridgeSetting.Snowflake, 1, 119, 120),
            listOf(TorBridgeSetting.None, 2, 79, 80),
        ).forEach { (route, patience, before, enough) ->
            val watch = TorRouteWatch(route as TorBridgeSetting, patience as Int)
            watch.onStatus(TorStatus.Bootstrapping(0))
            watch.seconds(before as Int)
            assertFalse("$route x$patience at ${before}s", watch.isBlocked)
            watch.seconds((enough as Int) - before)
            assertTrue("$route x$patience at ${enough}s", watch.isBlocked)
            assertEquals("no_progress", watch.trigger)
        }
    }

    @Test
    fun `a higher percentage resets the no-progress window`() {
        val watch = TorRouteWatch(TorBridgeSetting.None)
        watch.onStatus(TorStatus.Bootstrapping(0))
        watch.seconds(39)
        watch.onStatus(TorStatus.Bootstrapping(10))
        watch.seconds(39)

        assertFalse(watch.isBlocked)
        watch.seconds(1)
        assertTrue(watch.isBlocked)
    }

    @Test
    fun `time offline and time asleep do not count`() {
        val watch = TorRouteWatch(TorBridgeSetting.None)
        watch.onStatus(TorStatus.Bootstrapping(0))
        watch.seconds(30)
        watch.seconds(500, online = false)
        watch.seconds(500, asleep = true)

        assertFalse(watch.isBlocked)
        watch.seconds(10)
        assertTrue(watch.isBlocked)
    }

    @Test
    fun `a stall Arti names, held for 10 s, blocks once 15 s have passed`() {
        val watch = TorRouteWatch(TorBridgeSetting.None)
        watch.onStatus(TorStatus.Bootstrapping(5))
        watch.onStatus(TorStatus.Failed("blocked"))
        watch.seconds(14)
        assertFalse("not before the 15 s of a connection that has barely started", watch.isBlocked)
        watch.seconds(1)
        assertTrue(watch.isBlocked)
        assertEquals("code", watch.trigger)
    }

    @Test
    fun `a stall that clears before 10 s is no verdict`() {
        val watch = TorRouteWatch(TorBridgeSetting.None)
        watch.onStatus(TorStatus.Bootstrapping(5))
        watch.seconds(9)
        watch.onStatus(TorStatus.Failed("cant_reach_tor"))
        watch.seconds(8)
        watch.onStatus(TorStatus.Bootstrapping(6))
        watch.seconds(30)

        assertFalse(watch.isBlocked)
    }

    @Test
    fun `a wrong clock is never a verdict`() {
        val watch = TorRouteWatch(TorBridgeSetting.None)
        watch.onStatus(TorStatus.Failed("clock_skewed"))
        watch.seconds(3_600)

        assertFalse(watch.isBlocked)
    }

    @Test
    fun `leaving Ready opens a new window, four times as long`() {
        // the status after Ready, seconds of it that are not yet enough, seconds that are, and the trigger
        listOf(
            listOf(TorStatus.Failed("offline"), 59, 60, "code"),
            listOf(TorStatus.Bootstrapping(5), 159, 160, "no_progress"),
        ).forEach { (after, before, enough, trigger) ->
            val watch = TorRouteWatch(TorBridgeSetting.None)
            watch.onStatus(TorStatus.Bootstrapping(100))
            watch.onStatus(TorStatus.Ready)
            watch.seconds(1_000)
            assertFalse(watch.isBlocked)

            watch.onStatus(after as TorStatus)
            watch.seconds(before as Int)
            assertFalse("$after at ${before}s", watch.isBlocked)
            watch.seconds((enough as Int) - before)
            assertTrue("$after at ${enough}s", watch.isBlocked)
            assertEquals(trigger, watch.trigger)
        }
    }

    @Test
    fun `after Ready a named stall has to hold for 40 s`() {
        val watch = TorRouteWatch(TorBridgeSetting.None)
        watch.onStatus(TorStatus.Ready)
        watch.onStatus(TorStatus.Bootstrapping(5))
        watch.seconds(100)
        watch.onStatus(TorStatus.Failed("offline"))

        watch.seconds(39)
        assertFalse(watch.isBlocked)
        watch.seconds(1)
        assertTrue(watch.isBlocked)
        assertEquals("code", watch.trigger)
    }

    @Test
    fun `coming back online opens a new window, whatever Arti said while the phone had no network`() {
        val watch = TorRouteWatch(TorBridgeSetting.None)
        watch.onStatus(TorStatus.Bootstrapping(5))
        watch.onStatus(TorStatus.Failed("offline"))
        watch.seconds(14)

        watch.restartWindow()
        watch.seconds(14)

        assertFalse(watch.isBlocked)
        // Arti still says offline, and the status flow does not deliver the same value twice
        watch.seconds(1)
        assertTrue(watch.isBlocked)
        assertEquals("code", watch.trigger)
    }
}
