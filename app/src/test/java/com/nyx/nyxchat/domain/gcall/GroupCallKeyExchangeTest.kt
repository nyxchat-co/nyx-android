package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan.Effect
import com.nyx.nyxchat.domain.gcall.GroupCallKeyPlan.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TreeMap
import kotlin.random.Random

/**
 * The first contact of the participants of a call, each with a plan of its own, over a channel that takes [HOP] per message
 * (`docs/protocols/group-calls.md`, "Keys"). The iOS app runs the same rows. In every row each key of a plan of today goes only to
 * those who had proved themselves to it by then.
 */
class GroupCallKeyExchangeTest {
    private companion object {
        /** One message through the SFU. */
        const val HOP = 100L
        const val STEP = 50L

        /** A proven newcomer's welcome waits this long for others. */
        const val WELCOME = GroupCallKeyPlan.JOIN_BATCH_MS
        const val ASKED = GroupCallKeyPlan.MISSING_KEY_MS

        const val RUNS = 1_000
    }

    private enum class Kind { KEY, NEED, COVER }

    /** The app a seat runs. */
    private enum class App { TODAY, ANDROID_1_0, IOS_1_0 }

    /** Sent [at], from the [epoch]th key of its sender on. */
    private class Packet(val from: Party, val to: String, val kind: Kind, val at: Long, val epoch: Int)

    /** One seat in the room; a [silent] one says nothing. */
    private inner class Party(val pid: String, val member: String = pid.take(1), val app: App = App.TODAY, var silent: Boolean = false) {
        private val plan: (Event) -> List<Effect> = when (app) {
            App.TODAY -> GroupCallKeyPlan()::handle
            App.ANDROID_1_0 -> GroupCallKeyPlanOf10()::handle
            App.IOS_1_0 -> GroupCallKeyPlanOf10OnIos()::handle
        }
        val enteredAt = now

        /** Which of our keys our frames are under, and the one that is out but not in use yet. */
        var epoch = 0
        var pending: Int? = null

        /** Who proved themselves to us, when the first key of each came, and which key of each we hold. */
        val proven = HashSet<String>()
        val hears = HashMap<String, Long>()
        val held = HashMap<String, Int>()
        val effects = ArrayList<Pair<Long, Effect>>()

        /** Whom the room has told us of, and who has left. */
        val knows = HashSet<String>()
        val gone = HashSet<String>()

        /** Whose frames we cannot open. */
        val deafTo = HashSet<String>()

        fun handle(event: Event) {
            if (silent) return
            for (effect in plan(event)) {
                effects += now to effect
                when (effect) {
                    is Effect.SendOwn -> send(effect.to, effect.covers)
                    is Effect.RatchetAndSend -> send(effect.to, effect.covers)
                    is Effect.Rotate -> {
                        pending = epoch + 1
                        send(effect.to, effect.covers)
                    }
                    is Effect.SendNeed -> post(effect.to, Kind.NEED)
                    is Effect.SendCover -> post(effect.to, Kind.COVER)
                    is Effect.DropKey -> {
                        hears.remove(effect.pid)
                        held.remove(effect.pid)
                    }
                    Effect.Activate -> {
                        epoch = pending ?: epoch
                        pending = null
                    }
                }
            }
        }

        private fun send(to: List<String>, covers: List<String>) {
            if (app == App.TODAY) assertTrue("$pid sent its key to ${to - proven} without a proof", proven.containsAll(to))
            to.forEach { post(it, Kind.KEY) }
            covers.forEach { post(it, Kind.COVER) }
        }

        fun post(to: String, kind: Kind) {
            val packet = Packet(this, to, kind, now, pending ?: epoch)
            packets += packet
            if (lost(packet)) return
            // The data channel keeps the order
            val due = maxOf(now + hop(), lastDue[pid to to] ?: 0)
            lastDue[pid to to] = due
            later(due) { room[to]?.takeUnless { it.silent }?.receive(packet) }
        }

        private fun receive(packet: Packet) {
            val from = packet.from.pid
            // The iPhone's SDK drops data of a participant it does not know yet
            if (packet.kind == Kind.COVER || from in gone || (app == App.IOS_1_0 && from !in knows)) return
            proven += from
            if (packet.kind == Kind.NEED) return handle(Event.NeedReceived(from, packet.from.member, now))
            hears.putIfAbsent(from, now)
            held[from] = packet.epoch
            handle(Event.KeyReceived(from, packet.from.member, now))
        }

        fun told(other: Party, joined: Boolean) {
            knows += other.pid
            // Our own old seat belongs to nobody on our roster
            val whose = other.member.takeIf { it != member }
            if (whose == null && app == App.IOS_1_0) return
            handle(if (joined) Event.PeerJoined(other.pid, whose, now) else Event.PeerPresent(other.pid, whose, now))
        }

        /** The frame cryptor says once that the frames of a participant cannot be opened. */
        fun listen() = room.values.filter { it.pid in knows }.forEach {
            if (held[it.pid] == it.epoch) {
                deafTo -= it.pid
            } else if (deafTo.add(it.pid)) {
                handle(Event.KeyMissing(it.pid, now))
            }
        }

        fun toldGone(other: Party) {
            knows -= other.pid
            gone += other.pid
            handle(Event.PeerLeft(other.pid, now))
        }

        fun sent(to: Party, kind: Kind) = packets.count { it.from === this && it.to == to.pid && it.kind == kind }

        fun count(effect: Class<out Effect>) = effects.count { effect.isInstance(it.second) }
    }

    private var now = 0L
    private val packets = ArrayList<Packet>()
    private val lastDue = HashMap<Pair<String, String>, Long>()
    private val agenda = TreeMap<Long, MutableList<() -> Unit>>()
    private val room = LinkedHashMap<String, Party>()
    private var lost: (Packet) -> Boolean = { false }
    private var hop: () -> Long = { HOP }

    /** Whether frames flow, so that a key that is missing or old is noticed. */
    private var talking = false

    private fun later(at: Long, action: () -> Unit) {
        agenda.getOrPut(at) { ArrayList() } += action
    }

    /**
     * [new] connects: it finds those in the room as present, in the order they came, and each of them sees it join [seenAfter] that. One
     * that is [crossing] with it connected at the same moment, and each sees the other join.
     */
    private fun enter(new: Party, crossing: Party? = null, seenAfter: () -> Long = { 0 }) {
        val there = room.values.toList()
        room[new.pid] = new
        there.forEach { new.told(it, joined = it === crossing) }
        there.forEach { old ->
            val after = seenAfter()
            if (after == 0L) old.told(new, joined = true) else later(now + after) { if (room[new.pid] === new && room[old.pid] === old) old.told(new, joined = true) }
        }
    }

    private fun leave(party: Party) {
        room.remove(party.pid)
        room.values.forEach { it.toldGone(party) }
    }

    /** Moves the clock on by [ms]: what is due happens, then every plan has its tick. */
    private fun pass(ms: Long) {
        val until = now + ms
        while (now < until) {
            now += STEP
            while (agenda.isNotEmpty() && agenda.firstKey() <= now) agenda.pollFirstEntry()!!.value.forEach { it() }
            room.values.forEach { it.handle(Event.Tick(now)) }
            if (talking) room.values.forEach { it.listen() }
        }
    }

    private fun reset() {
        now = 0
        packets.clear()
        lastDue.clear()
        agenda.clear()
        room.clear()
        lost = { false }
        hop = { HOP }
        talking = false
    }

    /** Who does not hold the key another one's frames are under, leaving out two seats of 1.0. */
    private fun deaf(): List<String> = room.values.flatMap { y ->
        room.values.filter { it !== y && (it.app == App.TODAY || y.app == App.TODAY) && y.held[it.pid] != it.epoch }.map { "${y.app} ${y.pid} holds key ${y.held[it.pid]} of ${it.app} ${it.pid}" }
    }

    private class Heard(val name: String, val newcomerHears: Long, val otherHears: Long, val newcomer: App = App.TODAY, val other: App = App.TODAY, val lost: (Packet) -> Boolean = { false })

    @Test
    fun `a newcomer B and a participant A hear each other as soon as both have proved themselves`() {
        val unproven = { packet: Packet -> packet.kind == Kind.NEED && packet.at < ASKED }
        val mixed = listOf(App.ANDROID_1_0, App.IOS_1_0).flatMap { old ->
            listOf(
                Heard("2. N joins $old", newcomerHears = 2 * HOP + WELCOME, otherHears = 2 * HOP, other = old),
                Heard("3. $old joins N", newcomerHears = 2 * HOP + WELCOME, otherHears = HOP, newcomer = old),
            )
        }
        val today = listOf(
            Heard("1. N joins N", newcomerHears = 2 * HOP + WELCOME, otherHears = 2 * HOP),
            Heard("5. A's need to B missing", newcomerHears = 2 * HOP + WELCOME, otherHears = 3 * HOP + WELCOME) { it.from.pid == "a" && it.kind == Kind.NEED },
            Heard("6. Both blind needs lost", newcomerHears = ASKED + 2 * HOP + WELCOME, otherHears = ASKED + 3 * HOP + WELCOME, lost = unproven),
            Heard("7. A's key to B lost after the proof", newcomerHears = ASKED + GroupCallKeyPlan.NEED_REPEAT_MS + 2 * HOP, otherHears = 2 * HOP) { it.from.pid == "a" && it.kind == Kind.KEY && it.at < ASKED },
        )
        (today + mixed).forEach { row ->
            reset()
            val a = Party("a", app = row.other)
            val b = Party("b", app = row.newcomer)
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
    fun `4 - what B sends first arrives before A knows B, and is kept or dropped`() {
        val known = 2 * HOP
        val welcomed = known + HOP + WELCOME
        val asked = known + 2 * HOP
        val provedAnew = known + 3 * HOP + WELCOME
        class Row(val a: App, val b: App, val kept: Boolean, val bHears: Long, val aHears: Long)
        listOf(
            Row(App.TODAY, App.TODAY, kept = true, bHears = welcomed, aHears = asked),
            Row(App.TODAY, App.TODAY, kept = false, bHears = provedAnew, aHears = asked),
            Row(App.TODAY, App.ANDROID_1_0, kept = true, bHears = welcomed, aHears = HOP),
            Row(App.TODAY, App.ANDROID_1_0, kept = false, bHears = provedAnew, aHears = asked),
            Row(App.TODAY, App.IOS_1_0, kept = true, bHears = welcomed, aHears = HOP),
            Row(App.TODAY, App.IOS_1_0, kept = false, bHears = provedAnew, aHears = asked),
            // It sends no `need` to a joiner that proved itself early: its welcome is what proves it
            Row(App.ANDROID_1_0, App.TODAY, kept = true, bHears = welcomed, aHears = welcomed + HOP),
            Row(App.ANDROID_1_0, App.TODAY, kept = false, bHears = provedAnew, aHears = asked),
            Row(App.IOS_1_0, App.TODAY, kept = false, bHears = provedAnew, aHears = asked),
        ).forEach { row ->
            reset()
            val a = Party("a", app = row.a)
            val b = Party("b", app = row.b)
            if (!row.kept) lost = { it.from === b && it.at == 0L }
            enter(a)
            enter(b, seenAfter = { known })
            pass(20_000)

            assertEquals("${row.b} joins ${row.a}, kept: ${row.kept}, B hears A", row.bHears, b.hears["a"])
            assertEquals("${row.b} joins ${row.a}, kept: ${row.kept}, A hears B", row.aHears, a.hears["b"])
        }
    }

    @Test
    fun `the key of a 1_0 joiner arrives before its join does, while a rotation waits`() {
        listOf(App.ANDROID_1_0, App.IOS_1_0).forEach { old ->
            reset()
            talking = true
            val (a, c, d) = listOf("a", "c", "d").map { Party(it) }
            listOf(a, c, d).forEach { enter(it) }
            pass(20_000)

            leave(c)
            pass(1_000)
            val b = Party("b", app = old)
            enter(b, seenAfter = { 2 * HOP })
            pass(1_000)
            // The joiner makes a new key for this one, and sends it to those who proved themselves
            leave(d)
            pass(GroupCallKeyPlan.LEAVE_BATCH_MS + GroupCallKeyPlan.ACTIVATE_DELAY_MS + HOP)

            assertEquals("$old", 1, b.epoch)
            assertEquals("$old", emptyList<String>(), deaf())
        }
    }

    @Test
    fun `the key of a 1_0 joiner arrives before its join does, and the welcome is lost`() {
        listOf(App.ANDROID_1_0, App.IOS_1_0).forEach { old ->
            reset()
            val a = Party("a")
            var welcomes = 0
            lost = { it.from === a && it.kind == Kind.KEY && welcomes++ == 0 }
            enter(a)
            enter(Party("b", app = old), seenAfter = { 2 * HOP })
            pass(20_000)

            assertEquals("$old", emptyList<String>(), deaf())
        }
    }

    @Test
    fun `two who heard nothing of each other for 20 s do after one of them reconnects`() {
        val a = Party("a")
        val b = Party("b")
        lost = { now < 20_000 }
        enter(a)
        enter(b)
        pass(30_000)
        assertEquals(2, deaf().size)

        a.handle(Event.Resend(now))
        pass(5_000)

        assertEquals(emptyList<String>(), deaf())
    }

    @Test
    fun `nobody stays without a key, whoever joins, leaves and returns`() {
        for (old in listOf(App.TODAY, App.ANDROID_1_0, App.IOS_1_0)) {
            for (losesOne in listOf(false, true)) {
                for (seed in 1..RUNS) {
                    play(Random(seed), old, losesOne)
                    // Android 1.0 asks once at most for a key that a lost packet left old, and not within 5 s of its last `need`
                    val asksNoMore = if (losesOne) Regex("ANDROID_1_0 \\S+ holds key \\d.*") else null
                    assertEquals("$old, one packet lost: $losesOne, seed $seed", emptyList<String>(), deaf().filterNot { asksNoMore?.matches(it) == true })
                }
            }
        }
    }

    /** Three to five people in a call for up to 40 s, some with today's app and the rest with [old], then a minute of quiet. */
    private fun play(random: Random, old: App, losesOne: Boolean) {
        reset()
        fun steps(until: Int) = STEP * random.nextInt(until)
        hop = { STEP + steps(4) }
        talking = true
        if (losesOne) {
            var left = random.nextInt(40)
            lost = { it.kind != Kind.COVER && left-- == 0 }
        }
        fun sit(pid: String, member: String, app: App) = Party(pid, member, app).also { new ->
            enter(new, crossing = room.values.lastOrNull()?.takeIf { now - it.enteredAt <= HOP && random.nextBoolean() }, seenAfter = { steps(4) })
        }
        repeat(random.nextInt(3, 6)) { person ->
            val app = if (person == 0 || random.nextBoolean()) App.TODAY else old
            val comes = listOf(0L, steps(8), steps(400)).random(random)
            val stays = STEP * random.nextInt(4, 300)
            val leaves = random.nextBoolean()
            val returns = random.nextInt(10) < 7
            val away = steps(120)
            val noticed = steps(40)
            later(comes) {
                val seat = sit("p$person", "m$person", app)
                if (!leaves) return@later
                later(now + stays) { seat.silent = true }
                later(now + stays + noticed) { leave(seat) }
                if (returns) later(now + stays + away) { sit("p$person-again", "m$person", app) }
            }
        }
        pass(100_000)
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
        b.post("a", Kind.NEED)
        pass(20_000)

        assertEquals(at + 2 * HOP + WELCOME, b.hears["a"])
        assertEquals(at + 3 * HOP + WELCOME, a.hears["b"])
    }
}
