package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The line the turns stand in: how long it waits after a turn, by how that turn ended. */
@OptIn(ExperimentalCoroutinesApi::class)
class DialTurnsTest {

    private fun TestScope.turns(seed: Int) = DialTurns(ChatSpacing({ true }, Random(seed)), Random(seed)) { testScheduler.currentTime }

    /** How long the next turn waits after one that ended as [end]. */
    private suspend fun TestScope.waitAfter(turns: DialTurns, end: TurnEnd): Long {
        turns.take { end }
        val from = testScheduler.currentTime
        var at = from
        turns.take {
            at = testScheduler.currentTime
            TurnEnd.UNUSED
        }
        return at - from
    }

    @Test
    fun `the whole line pauses after a failed turn, longer after each in a row, until a turn moves something`() = runTest {
        val gap = AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS..AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS
        val steps = listOf(
            TurnEnd.FAILED to 30_000L..120_000L,
            TurnEnd.FAILED to 60_000L..240_000L,
            // A turn that was cut off says nothing: the next failure is the third in a row
            TurnEnd.STOPPED to gap,
            TurnEnd.FAILED to 120_000L..480_000L,
            TurnEnd.FAILED to 240_000L..600_000L,
            TurnEnd.FAILED to 300_000L..600_000L,
            TurnEnd.FAILED to 300_000L..600_000L,
            TurnEnd.MOVED to gap,
            TurnEnd.FAILED to 30_000L..120_000L,
        )
        val firstPauses = mutableSetOf<Long>()
        for (seed in 1..50) {
            val turns = turns(seed)
            steps.forEachIndexed { index, (end, window) ->
                val waited = waitAfter(turns, end)
                assertTrue("step $index, seed $seed: waited $waited ms, not within $window", waited in window)
                if (index == 0) firstPauses += waited
            }
        }
        assertTrue("the pause is drawn at random", firstPauses.size > 10)
    }

    @Test
    fun `a return time is drawn between the wait and twice it`() = runTest {
        val drawn = (1..100).map { turns(it).drawReturn(30_000) }

        assertTrue("$drawn", drawn.all { it in 30_000L..60_000L })
        assertTrue("the return is drawn at random", drawn.toSet().size > 10)
    }
}
