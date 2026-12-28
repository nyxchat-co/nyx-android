package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.diag.DiagGroupJoin
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.tor.TorNotRunningException
import com.nyx.nyxchat.data.tor.routeStore
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallJoinResult
import com.nyx.nyxchat.domain.gcall.PEEK_BUDGET_MS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupCallJoinClientTest {

    private fun grant(vararg edits: Pair<String, String?>): String {
        val members = linkedMapOf(
            "sfu" to "\"wss://media.example.org\"",
            "token" to "\"jwt\"",
            "ice_servers" to """[{"urls":["turns:media.example.org:5349"],"username":"1:ab","credential":"c"}]""",
            "ice_transport_policy" to "\"relay\"",
            "ttl_s" to "600",
        )
        for ((key, value) in edits) if (value == null) members.remove(key) else members[key] = value
        return members.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
    }

    @Test
    fun `a grant is taken only whole and relay-only`() {
        val accepted = mapOf(
            "not json" to "<html>",
            "any policy" to grant("ice_transport_policy" to "\"all\""),
            "no policy" to grant("ice_transport_policy" to null),
            "plain ws" to grant("sfu" to "\"ws://media.example.org\""),
            "no token" to grant("token" to "\"\""),
            "no servers" to grant("ice_servers" to "[]"),
            "servers not objects" to grant("ice_servers" to "[1]"),
            "server with no url" to grant("ice_servers" to """[{"urls":[]}]"""),
        ).filter { (_, text) -> GroupCallJoinClient.parseGrant(text) != null }.keys

        assertEquals(emptySet<String>(), accepted)
        val taken = GroupCallJoinClient.parseGrant(grant("ttl_s" to "30"))!!
        assertEquals(30, taken.ttlSeconds)
        assertEquals("1:ab", taken.iceServers.single().username)
        assertNotNull(GroupCallJoinClient.parseGrant(grant("ice_servers" to """[{"urls":"stun:a:3478"}]""")))
    }

    @Test
    fun `a peek answer is a count only when it is a whole non-negative n`() {
        mapOf(
            """{"n":3}""" to 3,
            """{"n":0}""" to 0,
            """{"n":-1}""" to null,
            """{"count":3}""" to null,
            "not json" to null,
            null to null,
        ).forEach { (text, count) -> assertEquals(text, count, GroupCallJoinClient.parseCount(text)) }
    }

    @Test
    fun `a 404 says that there is no such room only with the mediator's own body`() = runBlocking {
        listOf(
            Triple(404, """{"error":"not_found"}""", true),
            Triple(404, "", false),
            Triple(404, "<html>Not Found</html>", false),
            Triple(404, """{"error":"no_route"}""", false),
            Triple(503, """{"error":"not_found"}""", false),
        ).forEach { (code, body, notFound) ->
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()
            }.build()
            val answer = GroupCallJoinClient(routeStore(torForAll = false), http, "https://mediator.example.org".toHttpUrl(), Tor().client, {}, OnionFixtures.hosts).peek("room-a", "auth", patient = false)

            assertEquals("$code $body", notFound, answer.notFound)
            assertEquals("$code $body", null, answer.count)
        }
    }

    /**
     * What a client of [GroupCallJoinClient] on Tor asked for: the isolation key each client was made for and the keys given back.
     * A request waits for [proceed] after it has [entered], so a test can act while it is in flight.
     */
    private class Tor(val proceed: CountDownLatch = CountDownLatch(0)) {
        val made = CopyOnWriteArrayList<String>()
        val released = CopyOnWriteArrayList<String>()
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Boolean>()
        val client: suspend (String) -> OkHttpClient = { key ->
            made += key
            OkHttpClient.Builder().addInterceptor(
                Interceptor { chain ->
                    entered.complete(Unit)
                    proceed.await()
                    cancelled.complete(chain.call().isCanceled())
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body("""{"n":2}""".toResponseBody()).build()
                },
            ).build()
        }
    }

    @Test
    fun `a join and a peek over Tor use the key of their room, never the blob key, and two rooms have two keys`() = runBlocking {
        val tor = Tor()
        val client = GroupCallJoinClient(routeStore(torForAll = true), OkHttpClient(), null, tor.client, tor.released::add, OnionFixtures.hosts)
        client.hold("room-a")
        client.hold("room-b")

        client.peek("room-a", "auth", patient = false)
        client.peek("room-b", "auth", patient = false)
        client.join("room-a", "auth", "pid")
        client.release("room-a")

        assertEquals(listOf("nyx-gcall-room-a", "nyx-gcall-room-b", "nyx-gcall-room-a"), tor.made)
        assertEquals(listOf("nyx-gcall-room-a"), tor.released)
        client.release("room-b")
        assertEquals(listOf("nyx-gcall-room-a", "nyx-gcall-room-b"), tor.released)
    }

    @Test
    fun `a holder that lets go while the call's join is in flight leaves the key open until the call gives it back`() = runBlocking {
        val tor = Tor(CountDownLatch(1))
        val client = GroupCallJoinClient(routeStore(torForAll = true), OkHttpClient(), null, tor.client, tor.released::add, OnionFixtures.hosts)
        client.hold("room-a")
        client.hold("room-a")

        val join = async(Dispatchers.IO) { client.join("room-a", "auth", "pid") }
        tor.entered.await()
        client.release("room-a")
        tor.proceed.countDown()
        join.await()

        assertEquals(emptyList<String>(), tor.released)
        client.release("room-a")
        assertEquals(listOf("nyx-gcall-room-a"), tor.released)
    }

    @Test
    fun `a request that nobody holds the room for gives the key back when it is done`() = runBlocking {
        val tor = Tor()
        val client = GroupCallJoinClient(routeStore(torForAll = true), OkHttpClient(), null, tor.client, tor.released::add, OnionFixtures.hosts)

        client.peek("room-a", "auth", patient = false)

        assertEquals(listOf("nyx-gcall-room-a"), tor.released)
    }

    @Test
    fun `a peek that is over does not close the key under a join that is on its way`() = runBlocking {
        val tor = Tor(CountDownLatch(1))
        val client = GroupCallJoinClient(routeStore(torForAll = true), OkHttpClient(), null, tor.client, tor.released::add, OnionFixtures.hosts)
        val join = async(Dispatchers.IO) { client.join("room-a", "auth", "pid") }
        tor.entered.await()

        client.peek("room-a", "auth", patient = false)

        assertEquals(emptyList<String>(), tor.released)
        tor.proceed.countDown()
        join.await()
        assertEquals(listOf("nyx-gcall-room-a"), tor.released)
    }

    @Test
    fun `every third join of a call goes to the spare onion host, and a new call begins with the one that answered`() = runBlocking {
        val asked = CopyOnWriteArrayList<String>()
        val (live, spare) = OnionFixtures.hosts.hosts
        var up = setOf<String>()
        val client = GroupCallJoinClient(routeStore(torForAll = true), OkHttpClient(), null, { answering { url -> url.host.also { asked += it } in up } }, {}, OnionFixtures.hosts)
        fun asked() = asked.toList().also { asked.clear() }

        client.hold("room-a")
        // As many as the 30 s of a join hold
        repeat(11) { client.join("room-a", "auth", "pid", failed = it) }
        client.release("room-a")
        assertEquals(listOf(live, live, spare, live, live, spare, live, live, spare, live, live), asked())

        client.hold("room-a")
        repeat(2) { client.join("room-a", "auth", "pid", failed = it) }
        client.join("room-a", "auth", "pid")
        client.release("room-a")
        assertEquals("the next tap, while the chat still shows the call", listOf(live, live, live), asked())

        client.peek("room-b", "auth", patient = false)
        client.join("room-b", "auth", "pid")
        assertEquals("a peek that failed moves only the peeks", listOf(live, live), asked())

        up = setOf(spare)
        client.hold("room-c")
        listOf(0, 1, 2, 0).forEach { client.join("room-c", "auth", "pid", failed = it) }
        client.release("room-c")
        assertEquals("it stays with the host that answered", listOf(live, live, spare, spare), asked())
    }

    @Test
    fun `one dead circuit is left behind, so the second join is granted with the spare host down`() = runBlocking {
        val made = mutableListOf<String>()
        val released = mutableListOf<String>()
        val dead = "nyx-gcall-room-a"
        val client = GroupCallJoinClient(
            routeStore(torForAll = true),
            OkHttpClient(),
            null,
            { key ->
                made += key
                answering { key != dead && it.host == OnionFixtures.hosts.hosts.first() }
            },
            released::add,
            OnionFixtures.hosts,
        )
        client.hold("room-a")

        val granted = List(3) { client.join("room-a", "auth", "pid") is GroupCallJoinResult.Granted }
        client.release("room-a")

        assertEquals("the join after a drop does not go back to the dead one", listOf(false, true, true), granted)
        assertEquals(listOf(dead, "$dead-1", "$dead-1"), made)
        assertEquals(listOf(dead, "$dead-1"), released)
    }

    @Test
    fun `however many joins of a room fail, it opens eight keys at most, no two in a row the same, and gives each back once`() = runBlocking {
        val made = mutableListOf<String>()
        val released = mutableListOf<String>()
        val client = GroupCallJoinClient(
            routeStore(torForAll = true),
            OkHttpClient(),
            null,
            { key ->
                made += key
                answering { false }
            },
            released::add,
            OnionFixtures.hosts,
        )
        client.hold("room-a")

        repeat(20) { client.join("room-a", "auth", "pid") }
        client.release("room-a")

        assertEquals(8, made.toSet().size)
        assertTrue(made.zipWithNext().none { (before, after) -> before == after })
        assertEquals(made.toSet().toList(), released)
    }

    /** A client whose requests are answered with a grant where [up] says so, and fail else. */
    private fun answering(up: (HttpUrl) -> Boolean) = OkHttpClient.Builder().addInterceptor { chain ->
        if (!up(chain.request().url)) throw IOException()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("").body(grant().toResponseBody()).build()
    }.build()

    @Test
    fun `each join that failed leaves why in the diagnostic log`() = runBlocking {
        fun http(code: Int, body: String = "") = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()
        }.build()
        val silent = CountDownLatch(1)

        // Only the case that never gets an answer has a time that runs out
        class Case(val outcome: Int?, val failure: GroupCallFailure?, val attemptMs: Long = NO_HURRY_MS, val client: () -> OkHttpClient)
        listOf(
            Case(DiagGroupJoin.NO_ANSWER, GroupCallFailure.UNAVAILABLE) { answering { false } },
            Case(DiagGroupJoin.TIMED_OUT, GroupCallFailure.UNAVAILABLE, attemptMs = 50) {
                OkHttpClient.Builder().addInterceptor { chain ->
                    silent.await()
                    chain.proceed(chain.request())
                }.build()
            },
            Case(DiagGroupJoin.TOR_NOT_RUNNING, GroupCallFailure.UNAVAILABLE) { throw TorNotRunningException() },
            Case(DiagGroupJoin.HTTP_4XX, GroupCallFailure.GONE) { http(404) },
            Case(DiagGroupJoin.HTTP_4XX, GroupCallFailure.RATE_LIMITED) { http(429) },
            Case(DiagGroupJoin.HTTP_5XX, GroupCallFailure.UNAVAILABLE) { http(503) },
            Case(DiagGroupJoin.BAD_ANSWER, GroupCallFailure.UNAVAILABLE) { http(200, "<html>") },
            Case(null, null) { answering { true } },
        ).forEach { case ->
            DiagLog.drain()
            val result = GroupCallJoinClient(routeStore(torForAll = true), OkHttpClient(), null, { case.client() }, {}, OnionFixtures.hosts, joinAttemptMs = case.attemptMs).join("room-a", "auth", "pid")

            assertEquals("${case.outcome}", case.failure, (result as? GroupCallJoinResult.Failed)?.failure)
            assertEquals(listOfNotNull(case.outcome), DiagLog.drain().first.map { it.fields.first().value.toInt() })
        }
        silent.countDown()
    }

    @Test
    fun `a peek that has no answer in three seconds is cancelled and unknown`() = runBlocking {
        val proceed = CountDownLatch(1)
        val tor = Tor(proceed)
        val client = GroupCallJoinClient(routeStore(torForAll = true), OkHttpClient(), null, tor.client, tor.released::add, OnionFixtures.hosts, joinAttemptMs = NO_HURRY_MS)

        val started = System.nanoTime()
        val answer = client.peek("room-a", "auth", patient = false)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        proceed.countDown()

        assertEquals(null, answer.count)
        // No upper bound: how late the runner wakes up is not the client's
        assertTrue("took $tookMs ms", tookMs >= PEEK_BUDGET_MS)
        assertTrue(tor.cancelled.await())
    }

    @Test
    fun `a peek nobody waits for has the time of a join, and leaves a circuit that gave no answer to whoever is on it`() = runBlocking {
        val first = "nyx-gcall-room-a"
        listOf(
            Triple(true, listOf(null, 2), listOf(first, "$first-1")),
            Triple(false, listOf(null, null), listOf(first, first)),
        ).forEach { (patient, counts, keys) ->
            val made = CopyOnWriteArrayList<String>()
            val released = CopyOnWriteArrayList<String>()
            val hosts = CopyOnWriteArrayList<String>()
            val client = GroupCallJoinClient(
                routeStore(torForAll = true),
                OkHttpClient(),
                null,
                { key ->
                    made += key
                    OkHttpClient.Builder().addInterceptor { chain ->
                        hosts += chain.request().url.host
                        if (key == first) throw IOException("a dead circuit")
                        // Longer than a peek somebody waits for has
                        Thread.sleep(200)
                        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("").body("""{"n":2}""".toResponseBody()).build()
                    }.build()
                },
                released::add,
                OnionFixtures.hosts,
                joinAttemptMs = NO_HURRY_MS,
                peekBudgetMs = 50,
            )
            client.hold("room-a")

            assertEquals("patient: $patient", counts, List(2) { client.peek("room-a", "auth", patient).count })
            assertEquals("patient: $patient", keys, made)
            assertEquals("the same host", 1, hosts.toSet().size)
            assertEquals("no port closes under a join or a call", emptyList<String>(), released)
            client.release("room-a")
            assertEquals(keys.distinct(), released)
        }
    }

    @Test
    fun `off Tor a request opens no isolation key and there is none to give back`() = runBlocking {
        val tor = Tor()
        val client = GroupCallJoinClient(routeStore(torForAll = false), OkHttpClient(), null, tor.client, tor.released::add, OnionFixtures.hosts)

        client.hold("room-a")
        client.peek("room-a", "auth", patient = false)
        client.release("room-a")

        assertEquals(emptyList<String>(), tor.made + tor.released)
    }

    private companion object {
        /** More time than any answer here takes, however slow the machine. */
        const val NO_HURRY_MS = 60_000L
    }
}
