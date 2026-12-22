package com.nyx.nyxchat.ui.calls

import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.ui.chat.FloatingDate
import com.nyx.nyxchat.ui.chat.floatingDateLabel
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

internal class CallDay(val label: FloatingDate, val rows: List<CallLogRow>)

/** [rows], newest first, split by the calendar day of [zone] they started on, labelled as the chat's day pills are. */
internal fun groupByDay(rows: List<CallLogRow>, nowMs: Long, zone: ZoneId, locale: Locale): List<CallDay> = rows
    .groupBy { Instant.ofEpochMilli(it.startedAtMs).atZone(zone).toLocalDate() }
    .values
    .map { day -> CallDay(floatingDateLabel(day.first().startedAtMs, nowMs, zone, locale), day) }
