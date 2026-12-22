package com.nyx.nyxchat.ui.presence

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.security.PresenceInterval

/** The name of each rung, in the picker and in the sentences that use it. */
@StringRes
fun PresenceInterval.labelRes(): Int = when (this) {
    PresenceInterval.HOURS_24 -> R.string.presence_interval_24h
    PresenceInterval.DAYS_3 -> R.string.presence_interval_3d
    PresenceInterval.DAYS_7 -> R.string.presence_interval_7d
    PresenceInterval.DAYS_14 -> R.string.presence_interval_14d
    PresenceInterval.DAYS_30 -> R.string.presence_interval_30d
}
