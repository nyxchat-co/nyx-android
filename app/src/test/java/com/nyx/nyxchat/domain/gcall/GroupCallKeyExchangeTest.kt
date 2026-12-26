package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan.Effect
import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The first contact of the participants of a call, each with a plan of its own, over a channel that takes [HOP] per message
 * (`docs/protocols/group-calls.md`, "Keys"). The iOS app runs the same rows. In every row each key of a plan of today goes only to
 * those who had proved themselves to it by then.
 */
class GroupCallKeyExchangeTest {
    private companion object {
        /** One message through the SFU. */
        const val HOP = 100L
        const val STEP = 10L

        /** A proven newcomer's welcome waits this long for others. */
        const val WELCOME = GroupCallKeyPlan.JOIN_BATCH_MS
        const val ASKED = GroupCallKeyPlan.MISSING_KEY_MS
    }

    private enum class Kind { KEY, NEED, COVER }

    private class Packet(val from: Party, val to: String, val kind: Kind, val at: Long)

    /** One seat in the room; [of10] gives it the plan of the 1.0 apps, and a [silent] one says nothing. */
    private inner class Party(val pid: String, val member: String = pid.take(1), of10: Boolean = false, var silent: Boolean = false) {
        private val today = GroupCallKeyPlan().takeUnless { of10 }
        private val before = GroupCallKeyPlanOf10().takeIf { of10 }

        /** Who proved themselves to us, and when the first key of each came. */
        val proven = HashSet<String>()
        val hears = HashMap<String, Long>()
        val effects = ArrayList<Pair<Long, Effect>>()

        fun handle(event: Event) {
            if (silent) return
            for (effect in today?.handle(event) ?: before!!.handle(event)) {
                effects += now to effect
                when (effect) {
                    is Effect.SendOwn -> send(effect.to, effect.covers)
                    is Effect.RatchetAndSend -> send(effect.to, effect.covers)
                    is Effect.Rotate -> send(effect.to, effect.covers)
                    is Effect.SendNeed -> packets += Packet(this, effect.to, Kind.NEED, now)
                    is Effect.SendCover -> packets += Packet(this, effect.to, Kind.COVER, now)
                    is Effect.DropKey -> hears.remove(effect.pid)
                    Effect.Activate -> Unit
                }
            }
        }

        private fun send(to: List<String>, covers: List<String>) {
            if (today != null) assertTrue("$pid sent its key to ${to - proven} without a proof", proven.containsAll(to))
            to.forEach { packets += Packet(this, it, Kind.KEY, now) }
            covers.forEach { packets += Packet(this, it, Kind.COVER, now) }
        }

        fun sent(to: Party, kind: Kind) = packets.count { it.from === this && it.to == to.pid && it.kind == kind }

        fun count(effect: Class<out Effect>) = effects.count { effect.isInstance(it.second) }
    }

    private var now = 0L
    private val packets = ArrayList<Packet>()
    private val room = LinkedHashMap<String, Party>()
    private var lost: (Packet) -> Boolean = { false }

    /**
     * [new] connects: it finds those in the room as present, in the order they came, and each of them sees it join. One that is [crossing]
     * with it connected at the same moment, and each sees the other join.
     */
    private fun enter(new: Party, crossing: Party? = null) {
        room.values.forEach { there ->
            // Our own old seat belongs to nobody on our roster
            val member = there.member.takeIf { it != new.member }
            new.handle(if (there === crossing) Event.PeerJoined(there.pid, member, now) else Event.PeerPresent(there.pid, member, now))
            there.handle(Event.PeerJoined(new.pid, new.member.takeIf { it != there.member }, now))
        }
        room[new.pid] = new
    }

    private fun leave(party: Party) {
        room.remove(party.pid)
        room.values.forEach { it.handle(Event.PeerLeft(party.pid, now)) }
    }

    /** Moves the clock on by [ms], brings each packet that is not [lost] one hop after it was sent and ticks every plan. */
    private fun pass(ms: Long) {
        val until = now + ms
        while (now < until) {
            now += STEP
            packets.filter { it.at + HOP == now && !lost(it) }.forEach { packet ->
                val to = room[packet.to]?.takeUnless { it.silent } ?: return@forEach
                if (packet.kind == Kind.COVER) return@forEach
                to.proven += packet.from.pid
                if (packet.kind == Kind.KEY) to.hears.putIfAbsent(packet.from.pid, now)
                to.handle(if (packet.kind == Kind.KEY) Event.KeyReceived(packet.from.pid, packet.from.member, now) else Event.NeedReceived(packet.from.pid, packet.from.member, now))
            }
            room.values.forEach { it.handle(Event.Tick(now)) }
        }
    }

    private fun reset() {
        now = 0
        packets.clear()
        room.clear()
        lost = { false }
    }

    private class Heard(val name: String, val newcomerHears: Long, val otherHears: Long, val newcomerOf10: Boolean = false, val otherOf10: Boolean = false, val lost: (Packet) -> Boolean = { false })

    @Test
    fun `a newcomer B and a participant A hear each other as soon as both have proved themselves`() {
        val unproven = { packet: Packet -> packet.kind == Kind.NEED && packet.at < ASKED }
        listOf(
            Heard("1. N joins N", newcomerHears = 2 * HOP + WELCOME, otherHears = 2 * HOP),
            Heard("2. N joins O", newcomerHears = 2 * HOP + WELCOME, otherHears = 2 * HOP, otherOf10 = true),
            Heard("3. O joins N", newcomerHears = 2 * HOP + WELCOME, otherHears = HOP, newcomerOf10 = true),
            Heard("5. A's need to B missing", newcomerHears = 2 * HOP + WELCOME, otherHears = 3 * HOP + WELCOME) { it.from.pid == "a" && it.kind == Kind.NEED },
            Heard("6. Both blind needs lost", newcomerHears = ASKED + 2 * HOP + WELCOME, otherHears = ASKED + 3 * HOP + WELCOME, lost = unproven),
            Heard("7. A's key to B lost after the proof", newcomerHears = ASKED + GroupCallKeyPlan.NEED_REPEAT_MS + 2 * HOP, otherHears = 2 * HOP) { it.from.pid == "a" && it.kind == Kind.KEY && it.at < ASKED },
        ).forEach { row ->
            reset()
            val a = Party("a", of10 = row.otherOf10)
            val b = Party("b", of10 = row.newcomerOf10)
            lost = row.lost
            enter(a)
            enter(b)
            pass(20_000)

            assertEquals("${row.name}: B hears A", row.newcomerHears, b.hears["a"])
            assertEquals("${row.name}: A hears B", row.otherHears, a.hears["b"])
            if (row.name.startsWith("1.")) assertEquals("one key each way, and one need", listOf(1, 1, 1, 1), listOf(a.sent(b, Kind.KEY), b.sent(a, Kind.KEY), a.sent(b, Kind.NEED), b.sent(a, Kind.NEED)))
        }
    }

    @Test
    fun `4 - B's need arrives before A knows B`() {
        listOf(true to HOP + WELCOME, false to 3 * HOP + WELCOME).forEach { (proofKept, bHears) ->
            reset()
            val a = Party("a")
            val b = Party("b")
            if (!proofKept) lost = { it.from === b && it.at == 0L }
            room += listOf(a, b).associateBy { it.pid }
            b.handle(Event.PeerPresent("a", "a", now))
            pass(2 * HOP)
            val known = now
            a.handle(Event.PeerJoined("b", "b", now))
            pass(20_000)

            assertEquals("proof kept: $proofKept, B hears A", known + bHears, b.hears["a"])
            assertEquals("proof kept: $proofKept, A hears B", known + 2 * HOP, a.hears["b"])
        }
    }

    @Test
    fun `8 - two newcomers B and C at once`() {
        listOf(false, true).forEach { bothJoined ->
            reset()
            val a = Party("a")
            val b = Party("b")
            val c = Party("c")
            enter(a)
            enter(b)
            enter(c, crossing = b.takeIf { bothJoined })
            pass(10_000)

            assertEquals("A welcomes both with one ratchet step", 1, a.count(Effect.RatchetAndSend::class.java))
            assertEquals(mapOf("b" to 2 * HOP, "c" to 2 * HOP), a.hears)
            assertEquals(mapOf("a" to 2 * HOP + WELCOME, "c" to if (bothJoined) 2 * HOP + WELCOME else 2 * HOP), b.hears)
            assertEquals(mapOf("a" to 2 * HOP + WELCOME, "b" to 2 * HOP + WELCOME), c.hears)
        }
    }

    @Test
    fun `9 - B returns under a new pid`() {
        val a = Party("a")
        val old = Party("b1", member = "b")
        val new = Party("b2", member = "b")
        enter(a)
        enter(old)
        pass(20_000)

        // The SFU drops the old seat, which is dead by now, after it let the new one in
        old.silent = true
        val at = now
        enter(new)
        pass(1_000)
        leave(old)
        pass(10_000)

        assertEquals(at + 2 * HOP + WELCOME, new.hears["a"])
        assertEquals(at + 2 * HOP, a.hears["b2"])
        assertEquals(listOf(at + 1_000 + GroupCallKeyPlan.LEAVE_BATCH_MS to Effect.Rotate(listOf("b2"), emptyList())), a.effects.filter { it.second is Effect.Rotate })
    }

    @Test
    fun `10 - a rotation is pending at A when B proves itself`() {
        // Each leaver is one more reason to wait, up to ten seconds
        listOf(1, 4).forEach { leavers ->
            reset()
            val a = Party("a")
            val leaving = (1..leavers).map { Party("c$it", member = "c$it") }
            enter(a)
            leaving.forEach { enter(it) }
            pass(20_000)
            val welcomes = a.count(Effect.RatchetAndSend::class.java)

            leave(leaving.first())
            pass(1_000)
            val b = Party("b")
            val at = now
            enter(b)
            leaving.drop(1).forEach {
                pass(1_000)
                leave(it)
            }
            pass(15_000)

            assertEquals("$leavers left: no welcome", welcomes, a.count(Effect.RatchetAndSend::class.java))
            assertEquals("$leavers left: A hears B", at + 2 * HOP, a.hears["b"])
            val rotated = a.effects.last { it.second is Effect.Rotate }
            assertTrue("$leavers left: B gets the fresh key", "b" in (rotated.second as Effect.Rotate).to)
            assertEquals("$leavers left: B hears A", if (leavers == 1) at + 2_000 + HOP else at + ASKED + 2 * HOP, b.hears["a"])
        }
    }

    @Test
    fun `11 - a silent pid of a member, present first`() {
        val silent = Party("y1", member = "y", silent = true)
        val b = Party("b")
        enter(silent)
        enter(b)
        pass(60_000)
        leave(silent)
        pass(20_000)

        assertEquals("needs", GroupCallKeyPlan.BLIND_PER_PID, b.sent(silent, Kind.NEED))
        assertEquals("keys", 0, b.sent(silent, Kind.KEY))
        assertEquals("rotations", 0, b.count(Effect.Rotate::class.java))
    }

    @Test
    fun `12 - nine silent pids of member Y present, then the real Y`() {
        listOf(true, false).forEach { present ->
            reset()
            val silent = (1..9).map { Party("y$it", member = "y", silent = true) }
            val y = Party("y")
            val b = Party("b")
            silent.forEach { enter(it) }
            if (present) enter(y)
            enter(b)
            if (!present) enter(y)
            pass(20_000)

            assertEquals("Y present: $present, needs", GroupCallKeyPlan.BLIND_BUDGET, silent.count { b.sent(it, Kind.NEED) == 1 })
            assertEquals("Y present: $present, keys", 0, silent.sumOf { b.sent(it, Kind.KEY) })
            assertEquals("Y present: $present, Y hears B", if (present) 2 * HOP else 2 * HOP + WELCOME, y.hears["b"])
            assertEquals("Y present: $present, B hears Y", 3 * HOP + WELCOME, b.hears["y"])
        }
    }

    @Test
    fun `13 - a pid proves itself after 40 s`() {
        val a = Party("a")
        val b = Party("b")
        lost = { it.at < 40_000 }
        enter(a)
        enter(b)
        pass(40_000)
        assertEquals("nothing sent but needs and covers", 0, a.sent(b, Kind.KEY) + b.sent(a, Kind.KEY))

        val at = now
        packets += Packet(b, "a", Kind.NEED, now)
        pass(20_000)

        assertEquals(at + 2 * HOP + WELCOME, b.hears["a"])
        assertEquals(at + 3 * HOP + WELCOME, a.hears["b"])
    }
}
