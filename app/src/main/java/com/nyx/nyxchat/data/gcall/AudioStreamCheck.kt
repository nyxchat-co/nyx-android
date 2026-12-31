package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.StatEntry

/** An audio stream the connection receives, as its statistics name it, and how many packets it has had. */
internal data class AudioStream(val id: String, val track: String?, val section: String?, val packets: Long = 0)

internal enum class StreamVerdict { CLEAR, MUTE, END }

internal fun audioStreams(report: List<StatEntry>): List<AudioStream> = report
    .filter { it.type == "inbound-rtp" && (it.members["kind"] ?: it.members["mediaType"]) == "audio" }
    .map { AudioStream(it.id, it.members["trackIdentifier"] as? String, it.members["mid"] as? String, (it.members["packetsReceived"] as? Number)?.toLong() ?: 0) }

/** The ids of the [streams] that are not the one stream of a track of [known] in their section. */
internal fun strangers(streams: List<AudioStream>, known: Set<String>): Set<String> {
    val ofTrack = streams.groupingBy { it.track }.eachCount()
    val inSection = streams.groupingBy { it.section }.eachCount()
    return streams
        .filter { it.track == null || it.track !in known || ofTrack.getValue(it.track) > 1 || (it.section != null && inSection.getValue(it.section) > 1) }
        .mapTo(HashSet()) { it.id }
}

/**
 * The readings of the statistics, one after another. A stranger counts in a reading only when something arrived on it since the
 * one before, since an entry outlives what it received; in the first reading it appears in, that is anything at all. A stranger
 * that counts asks for [StreamVerdict.MUTE], and for [StreamVerdict.END] once it has counted [confirmAfter] readings after its
 * first, with no more than [quiet] readings between two that it counted in.
 */
internal class StreamWatch(private val confirmAfter: Int, private val quiet: Int) {
    private class Heard(val since: Int, var last: Int)

    private var reading = 0
    private var packets = emptyMap<String, Long>()
    private val heard = HashMap<String, Heard>()

    /** [present] are the tracks there are now, [known] those and the ones that have only just left. */
    fun read(streams: List<AudioStream>, present: Set<String>, known: Set<String>): StreamVerdict {
        reading++
        val live = streams.filter { it.packets > (packets[it.id] ?: 0) }.mapTo(HashSet()) { it.id }
        packets = streams.associate { it.id to it.packets }
        // The entry a track that left has behind it shares no section with the one that took its place
        val there = streams.filter { it.id in live || it.track in present }
        val now = strangers(there, known).filter { it in live }
        heard.values.removeAll { reading - it.last > quiet }
        now.forEach { heard.getOrPut(it) { Heard(reading, reading) }.last = reading }
        return when {
            now.isEmpty() -> StreamVerdict.CLEAR
            now.any { reading - heard.getValue(it).since >= confirmAfter } -> StreamVerdict.END
            else -> StreamVerdict.MUTE
        }
    }

    /** A reconnect makes new streams under names the old ones had: nothing read before it counts after it. */
    fun forget() {
        packets = emptyMap()
        heard.clear()
    }
}
