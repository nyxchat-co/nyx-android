package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan.Effect
import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** When and to whom a participant's key goes (`docs/protocols/group-calls.md`, "Keys"); the iOS app runs the same table. */
class GroupCallKeyPlanTest {
    private val plan = GroupCallKeyPlan()

    private fun present(pid: String, member: String? = "bob") = plan.handle(Event.PeerPresent(pid, member, 0))

    private fun joined(pid: String, now: Long, member: String? = "bob") = plan.handle(Event.PeerJoined(pid, member, now))

    private fun key(pid: String, now: Long, member: String = "bob") = plan.handle(Event.KeyReceived(pid, member, now))

    private fun need(pid: String, now: Long, member: String = "bob") = plan.handle(Event.NeedReceived(pid, member, now))

    private fun left(pid: String, now: Long) = plan.handle(Event.PeerLeft(pid, now))

    /** Every effect the clock makes between [from] and [to], in steps of 100 ms. */
    private fun run(from: Long, to: Long): List<Pair<Long, Effect>> = (from..to step 100).flatMap { t -> plan.handle(Event.Tick(t)).map { t to it } }

    @Test
    fun `the timer is due when a key is missing, a leave batch closes or a switch comes, and not while nothing is pending`() {
        val due = mutableListOf<Long?>(plan.nextDue)
        present("a")
        due += plan.nextDue
        key("a", 500)
        due += plan.nextDue
        left("a", 1_000)
        due += plan.nextDue
        plan.handle(Event.Tick(4_000))
        due += plan.nextDue
        plan.handle(Event.Tick(4_250))
        due += plan.nextDue

        assertEquals(listOf(null, GroupCallKeyPlan.MISSING_KEY_MS, null, 1_000 + GroupCallKeyPlan.LEAVE_BATCH_MS, 4_000 + GroupCallKeyPlan.ACTIVATE_DELAY_MS, null), due)
    }

    @Test
    fun `a seat of our own gets two covers as a pair gets two messages, is asked for nothing and is rotated for when it leaves`() {
        present("bob-1")
        key("bob-1", 0)

        val arrived = plan.handle(Event.Own("ours", 1_000))
        val after = run(1_000, 20_000).map { it.second }
        left("ours", 20_000)
        val rotated = run(20_000, 24_000).map { it.second }

        assertEquals(listOf(Effect.SendCover("ours")), arrived)
        assertEquals(listOf(Effect.SendCover("ours")), after)
        assertEquals(listOf(Effect.Rotate(listOf("bob-1"), emptyList()), Effect.Activate), rotated.filter { it !is Effect.DropKey })
    }

    @Test
    fun `a member has eight blind sends out per connect, a proof gives back what it cost, and any further pseudonym gets a cover`() {
        class Row(val case: String, val pids: List<Pair<String, String?>>, val proves: List<String> = emptyList(), val next: Pair<String, String?>, val expected: Effect)
        val eight = (1..8).map { "p$it" to "bob" }

        listOf(
            Row("the eighth pseudonym of one member", eight.take(7), next = "p8" to "bob", expected = Effect.SendNeed("p8")),
            Row("the ninth", eight, next = "p9" to "bob", expected = Effect.SendCover("p9")),
            Row("the ninth, after one of them proved itself", eight, proves = listOf("p3"), next = "p9" to "bob", expected = Effect.SendNeed("p9")),
            Row("another member", eight, next = "c1" to "carol", expected = Effect.SendNeed("c1")),
            Row("a pseudonym of nobody on the roster", emptyList(), next = "x" to null, expected = Effect.SendCover("x")),
        ).forEach { row ->
            val fresh = GroupCallKeyPlan()
            row.pids.forEach { (pid, member) -> assertEquals(row.case, listOf(Effect.SendNeed(pid)), fresh.handle(Event.PeerPresent(pid, member, 0))) }
            row.proves.forEach { fresh.handle(Event.NeedReceived(it, "bob", 100)) }

            assertEquals(row.case, listOf(row.expected), fresh.handle(Event.PeerJoined(row.next.first, row.next.second, 200)))
        }
    }

    @Test
    fun `a joiner is welcomed only once it is proven and proofs within half a second share one ratchet step`() {
        present("alice", "alice")
        key("alice", 0, "alice")
        joined("j1", 1_000, "bob")
        joined("j2", 1_000, "carol")
        joined("ghost", 1_000, "dave")

        val before = run(1_000, 5_000)
        key("j1", 6_000)
        key("j2", 6_400, "carol")
        val after = run(6_000, 8_000)

        assertTrue("an unproven joiner causes no ratchet step", before.none { it.second is Effect.RatchetAndSend })
        assertEquals(listOf(6_500L to Effect.RatchetAndSend(listOf("j1", "j2"), covers = listOf("alice", "ghost"))), after.filter { it.second is Effect.RatchetAndSend })
    }

    @Test
    fun `leaves within three seconds share one rotation, deferred at most ten, to proven participants only`() {
        class Row(val case: String, val leaves: List<Long>, val rotatesAt: Long)

        listOf(
            Row("one leave", listOf(1_000), 4_000),
            Row("three leaves in three seconds", listOf(1_000, 2_000, 3_000), 6_000),
            Row("a leave every 2 s is capped at 10 s", listOf(1_000, 3_000, 5_000, 7_000, 9_000), 11_000),
        ).forEach { row ->
            val fresh = GroupCallKeyPlan()
            listOf("a", "b", "c", "d", "e").forEachIndexed { index, pid ->
                fresh.handle(Event.PeerPresent(pid, "m$index", 0))
                fresh.handle(Event.KeyReceived(pid, "m$index", 0))
            }
            fresh.handle(Event.PeerPresent("s", "m6", 0))
            val leavers = listOf("a", "b", "c", "d", "e").take(row.leaves.size)
            row.leaves.zip(leavers).forEach { (at, pid) -> fresh.handle(Event.PeerLeft(pid, at)) }

            val rotations = (0L..15_000 step 100).flatMap { t -> fresh.handle(Event.Tick(t)).map { t to it } }.filter { it.second is Effect.Rotate }

            val remaining = listOf("a", "b", "c", "d", "e").drop(row.leaves.size)
            assertEquals(row.case, listOf(row.rotatesAt to Effect.Rotate(remaining, covers = listOf("s"))), rotations)
        }
    }

    @Test
    fun `our own switch comes a quarter of a second after the rotation`() {
        present("a")
        key("a", 0)
        present("b", "carol")
        key("b", 0, "carol")
        left("a", 1_000)

        val effects = run(1_000, 5_000).filter { it.second is Effect.Rotate || it.second == Effect.Activate }

        assertEquals(listOf(4_000L to Effect.Rotate(listOf("b"), emptyList()), 4_300L to Effect.Activate), effects)
    }

    @Test
    fun `the key of a leaver is dropped at once, and a leave of someone who never had ours rotates nothing`() {
        present("a")
        joined("late", 1_000)

        val effects = left("late", 2_000)

        assertEquals(listOf(Effect.DropKey("late")), effects)
        assertTrue(run(2_000, 20_000).none { it.second is Effect.Rotate })
    }

    @Test
    fun `a ratchet step is not taken while a rotation is switching keys`() {
        present("a")
        key("a", 0)
        present("b", "carol")
        key("b", 0, "carol")
        left("a", 1_000)
        run(1_000, 3_900)
        joined("j", 3_950, "dave")
        key("j", 3_960, "dave")

        val effects = run(4_000, 6_000).map { it.second }.filter { it is Effect.Rotate || it is Effect.RatchetAndSend }

        assertEquals(listOf(Effect.Rotate(listOf("b", "j"), emptyList())), effects)
    }

    @Test
    fun `a need proves its sender and is answered once per five seconds per asker`() {
        present("a")
        joined("j", 1_000)

        val first = need("j", 2_000)
        val welcome = run(2_000, 2_600).map { it.second }.filterIsInstance<Effect.RatchetAndSend>()
        val again = need("j", 3_000)
        val later = need("j", 7_000)
        val other = need("a", 3_000)

        assertTrue("a need from a joiner is answered by its welcome", first.isEmpty())
        assertEquals(listOf(Effect.RatchetAndSend(listOf("j"), covers = listOf("a"))), welcome)
        assertTrue(again.isEmpty())
        assertEquals(listOf(Effect.SendOwn(listOf("j"))), later)
        assertEquals("a proven present participant is answered at once", listOf(Effect.SendOwn(listOf("a"))), other)
        assertEquals(listOf("a", "j"), plan.proven)
    }

    @Test
    fun `a key that has not come is asked for at three seconds, an unproven participant three times in all`() {
        present("p1", "m1")
        present("p2", "m2")
        present("p3", "m3")
        key("p3", 0, "m3")

        val asked = run(0, 30_000).filter { it.second is Effect.SendNeed }

        assertEquals(listOf(3_000L, 8_000L).flatMap { at -> listOf(at to Effect.SendNeed("p1"), at to Effect.SendNeed("p2")) }, asked)
    }

    @Test
    fun `a proven participant with no key is asked for it every five seconds`() {
        present("p1")
        need("p1", 500)

        val asked = run(0, 14_000).filter { it.second is Effect.SendNeed }

        assertEquals(listOf(3_000L, 8_000L, 13_000L), asked.map { it.first })
    }

    @Test
    fun `the failing frames of a proven participant ask for its key every five seconds until it comes, those of an unproven one never`() {
        assertEquals("a joiner is sent a need at once", listOf(Effect.SendNeed("j")), joined("j", 1_000))
        assertTrue("unproven", plan.handle(Event.KeyMissing("j", 6_000)).isEmpty())
        key("j", 6_000)
        assertEquals("proven", listOf(Effect.SendNeed("j")), plan.handle(Event.KeyMissing("j", 6_100)))
        key("j", 6_200)
        assertTrue("asked a moment ago", plan.handle(Event.KeyMissing("j", 7_000)).isEmpty())

        val asked = run(7_000, 17_000).filter { it.second is Effect.SendNeed }
        key("j", 17_000)

        assertEquals(listOf(11_100L, 16_100L), asked.map { it.first })
        assertTrue(run(17_000, 30_000).none { it.second is Effect.SendNeed })
    }

    @Test
    fun `a key that comes before its sender shows counts when the sender appears`() {
        key("j", 500)

        val effects = joined("j", 800)

        assertEquals("we prove ourselves to it at once", listOf(Effect.SendNeed("j")), effects)
        assertEquals(listOf(1_300L to Effect.RatchetAndSend(listOf("j"), emptyList())), run(800, 2_000))
        assertEquals(listOf("j"), plan.proven)
    }

    @Test
    fun `a pseudonym that later maps to a member is treated as if it had arrived mapped`() {
        present("x", null)

        val effects = plan.handle(Event.Mapped("x", "bob", 3_000))

        assertEquals(listOf(Effect.SendNeed("x")), effects)
    }

    @Test
    fun `after a reconnect our key goes to each proven participant, and a need to everyone, whose count starts again`() {
        present("a")
        key("a", 0)
        present("b", "carol")
        present("ghost", "dave")
        need("b", 0, "carol")
        key("b", 0, "carol")
        run(0, 8_900)

        val effects = plan.handle(Event.Resend(9_000))

        assertEquals(
            listOf(Effect.SendOwn(listOf("a", "b"), covers = listOf("ghost")), Effect.SendNeed("a"), Effect.SendNeed("b"), Effect.SendNeed("ghost")),
            effects,
        )
        assertEquals(listOf(14_000L, 19_000L), run(9_000, 40_000).filter { it.second == Effect.SendNeed("ghost") }.map { it.first })
    }

    @Test
    fun `a reconnect that finds one participant gone rotates once, and brings the fresh key to a new one`() {
        present("a")
        key("a", 0)
        present("b", "carol")
        key("b", 0, "carol")

        left("a", 9_000)
        joined("n", 9_000, "dave")
        plan.handle(Event.Resend(9_000))
        key("n", 9_100, "dave")
        val effects = run(9_000, 14_000).map { it.second }

        assertEquals(emptyList<Effect>(), effects.filterIsInstance<Effect.RatchetAndSend>())
        assertEquals(listOf(Effect.Rotate(listOf("b", "n"), emptyList())), effects.filterIsInstance<Effect.Rotate>())
    }
}
