package com.nyx.nyxchat.data.call.webrtc

import com.nyx.nyxchat.data.call.StatEntry
import livekit.org.webrtc.RTCStatsReport

/** A `getStats` report in the neutral form [com.nyx.nyxchat.data.call.RelayStatsGuard] reads: each entry's type, id and members as libwebrtc names them. */
internal object StatsMapper {
    fun map(report: RTCStatsReport): List<StatEntry> = report.statsMap.values.map { stats -> StatEntry(stats.type, stats.id, stats.members.toMap()) }
}
