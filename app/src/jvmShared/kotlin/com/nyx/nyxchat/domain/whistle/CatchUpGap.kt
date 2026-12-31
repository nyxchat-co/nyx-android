package com.nyx.nyxchat.domain.whistle

import com.nyx.nyxchat.constants.AppConstants
import kotlin.math.ln
import kotlin.random.Random

/** The gap between one mailbox and the next, so that the two are not written on one beat: exponential with a mean of 8 s, held to 2 to 30 s. */
fun catchUpGap(random: Random): Long {
    val raw = -AppConstants.Mailbox.CATCH_UP_GAP_MEAN_MS * ln(1.0 - random.nextDouble())
    return raw.toLong().coerceIn(AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS, AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
}
