package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.StatEntry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger

class AudioStreamCheckTest {

    private fun stream(id: String, track: String?, section: String?, packets: Long = 0) = AudioStream(id, track, section, packets)

    @Test
    fun `a stream is a stranger unless it is the one stream of a known track in its section`() {
        class Case(val name: String, val streams: List<AudioStream>, val strangers: Set<String>)
        val known = stream("a", "known", "0")
        listOf(
            Case("nothing received", emptyList(), emptySet()),
            Case("known tracks, each in its own section", listOf(known, stream("b", "other", "1")), emptySet()),
            Case("a track nobody knows", listOf(known, stream("b", "stranger", "1")), setOf("b")),
            Case("a stream that names no track", listOf(stream("b", null, "1")), setOf("b")),
            Case("a second stream in a section", listOf(known, stream("b", "other", "0")), setOf("a", "b")),
            Case("a second stream under one track", listOf(known, stream("b", "known", "1")), setOf("a", "b")),
            Case("streams that name no section", listOf(stream("a", "known", null), stream("b", "other", null)), emptySet()),
        ).forEach { case -> assertEquals(case.name, case.strangers, strangers(case.streams, setOf("known", "other"))) }
    }

    @Test
    fun `a stranger that receives mutes at once and ends the call when it lasts`() {
        class Case(val name: String, val readings: List<List<AudioStream>>, val verdicts: List<StreamVerdict>)
        fun one(vararg packets: Long) = packets.map { listOf(stream("a", "stranger", "0", it)) }
        val clear = StreamVerdict.CLEAR
        val mute = StreamVerdict.MUTE
        val end = StreamVerdict.END
        listOf(
            Case("nothing received on it", one(0, 0), listOf(clear, clear)),
            Case("an entry left behind, after its one late packet", one(1, 1, 1), listOf(mute, clear, clear)),
            Case("it goes on", one(1, 2, 3, 4, 5), listOf(mute, mute, mute, mute, end)),
            Case("it pauses briefly", one(1, 1, 2, 2, 3), listOf(mute, clear, mute, clear, end)),
            Case("it is back after a long pause", one(1, 1, 1, 1, 2), listOf(mute, clear, clear, clear, mute)),
            Case(
                "one after another",
                (1L..6L).map { listOf(stream("s$it", "stranger-$it", "$it", 1)) },
                List(6) { mute },
            ),
            Case(
                "a second stream beside a known one that sends nothing",
                listOf(listOf(stream("k", "known", "0", 7), stream("a", "known", "0", 0)), listOf(stream("k", "known", "0", 7), stream("a", "known", "0", 1))),
                // The first reading is the known stream's own first
                listOf(mute, mute),
            ),
            Case(
                "the entry of a track that has left does not make its section shared",
                listOf(listOf(stream("a", "gone", "0", 5)), listOf(stream("a", "gone", "0", 5), stream("k", "known", "0", 3))),
                listOf(mute, clear),
            ),
        ).forEach { case ->
            val watch = StreamWatch(confirmAfter = 4, quiet = 2)
            assertEquals(case.name, case.verdicts, case.readings.map { watch.read(it, present = setOf("known"), known = setOf("known")) })
        }
    }

    @Test
    fun `what was read before a reconnect counts for nothing`() {
        val watch = StreamWatch(confirmAfter = 1, quiet = 2)
        fun read(packets: Long) = watch.read(listOf(stream("a", "stranger", "0", packets)), present = emptySet(), known = emptySet())
        assertEquals(StreamVerdict.MUTE, read(1))

        watch.forget()

        assertEquals(StreamVerdict.MUTE, read(2))
        assertEquals(StreamVerdict.END, read(3))
    }

    @Test
    fun `only inbound audio is read from a report`() {
        val report = listOf(
            StatEntry("inbound-rtp", "in-1", mapOf("kind" to "audio", "trackIdentifier" to "t1", "mid" to "0", "packetsReceived" to BigInteger.TEN)),
            StatEntry("inbound-rtp", "in-2", mapOf("mediaType" to "audio")),
            StatEntry("inbound-rtp", "in-3", mapOf("kind" to "video", "trackIdentifier" to "t3")),
            StatEntry("outbound-rtp", "out-1", mapOf("kind" to "audio")),
        )

        assertEquals(listOf(stream("in-1", "t1", "0", 10), stream("in-2", null, null)), audioStreams(report))
    }
}
