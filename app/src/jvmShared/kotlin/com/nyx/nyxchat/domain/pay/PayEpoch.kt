package com.nyx.nyxchat.domain.pay

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset

/** The epochs of `docs/protocols/pay.md`: UTC calendar months written `YYYY-MM`. */
object PayEpoch {
    /** Tokens of an epoch are issued and accepted from this long before it starts. */
    const val EARLY_MS = 7L * 24 * 60 * 60 * 1000

    fun of(millis: Long): String = YearMonth.from(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC)).toString()

    fun next(epoch: String): String = YearMonth.parse(epoch).plusMonths(1).toString()

    fun previous(epoch: String): String = YearMonth.parse(epoch).minusMonths(1).toString()

    fun startMillis(epoch: String): Long = YearMonth.parse(epoch).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    /** The epochs a wallet should hold at [millis]: this month's, and next month's from a week before it starts. */
    fun wanted(millis: Long): List<String> {
        val current = of(millis)
        val next = next(current)
        return if (millis >= startMillis(next) - EARLY_MS) listOf(current, next) else listOf(current)
    }
}
