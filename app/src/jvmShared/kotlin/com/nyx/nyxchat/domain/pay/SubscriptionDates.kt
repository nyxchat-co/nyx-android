package com.nyx.nyxchat.domain.pay

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/** The date the issuer gives a code that never ends. It is kept as who holds such a code, never as a date. */
val LIFETIME_DAY: LocalDate = LocalDate.of(9999, 12, 31)

enum class BillingPeriod { MONTHLY, YEARLY }

/** What the date row of the subscription says of its date. */
enum class DateLabel { RENEWS_ON, ENDS_ON, VALID_UNTIL, ENDED_ON }

/**
 * How the held purchase bills: the base plan this install bought it with, as Play does not say it of a held purchase.
 * Without it, a date more than a month away can only be a yearly plan.
 */
fun billingPeriodOf(held: PlayHolding?, choices: List<PlanChoice>, lastBase: String?, lastDay: LocalDate?, today: LocalDate): BillingPeriod? {
    held ?: return null
    val bought = choices.firstOrNull { it.productId in held.products && basePlanOf(it.productId, it.basePlanId, held.token) == lastBase }
    return when {
        bought?.billingPeriod == "P1M" -> BillingPeriod.MONTHLY
        bought?.billingPeriod == "P1Y" -> BillingPeriod.YEARLY
        lastDay != null && lastDay > today.plusDays(YEARLY_BEYOND_DAYS) -> BillingPeriod.YEARLY
        else -> null
    }
}

/** The last day a renewing purchase is paid for, moved a period at a time past [today] when the issuer was last asked before the renewal; null when the period is not known. */
fun renewalDay(lastDay: LocalDate?, period: BillingPeriod?, today: LocalDate): LocalDate? {
    lastDay ?: return null
    if (lastDay >= today) return lastDay
    period ?: return null
    var periods = 1L
    while (true) {
        val next = if (period == BillingPeriod.MONTHLY) lastDay.plusMonths(periods) else lastDay.plusYears(periods)
        if (next >= today) return next
        periods++
    }
}

/** The last day of what is paid for and will not renew: the tokens of the month outlive the purchase, so the month's end is its floor. */
fun endingDay(lastDay: LocalDate?, hasBatch: Boolean, today: LocalDate): LocalDate? {
    val monthEnd = if (hasBatch) YearMonth.from(today).atEndOfMonth() else null
    return listOfNotNull(lastDay, monthEnd).maxOrNull()
}

/** The days left to [date] when they are worth saying: always for the free month, else within a month. */
fun daysLeftTo(date: LocalDate, today: LocalDate, always: Boolean): Int? {
    val days = ChronoUnit.DAYS.between(today, date).toInt()
    return days.takeIf { it >= 0 && (always || it <= SAID_WITHIN_DAYS) }
}

private const val YEARLY_BEYOND_DAYS = 31L
private const val SAID_WITHIN_DAYS = 30
