package com.nyx.nyxchat.domain.security

import com.nyx.nyxchat.constants.AppConstants

/**
 * The choices the user can make for how long Nyx may sit in the background before it re-locks.
 *
 * The set is deliberately short and coarse. Free-form entry would let a user type a value long
 * enough to defeat the control entirely (see the threat model on [AppLockPolicy]); four rungs
 * cover the real trade-off between "handed my phone over at a border" and "switched to the
 * camera to copy a code".
 *
 * [DEFAULT] mirrors [AppConstants.Security.APP_LOCK_TIMEOUT_MS], which stays the source of truth
 * for the value applied before the user has ever visited Settings.
 */
enum class AppLockTimeout(val millis: Long) {
    THIRTY_SECONDS(30_000L),
    ONE_MINUTE(60_000L),
    FIVE_MINUTES(300_000L),
    FIFTEEN_MINUTES(900_000L),
    ;

    companion object {
        /** The rung matching the shipped default timeout. */
        val DEFAULT: AppLockTimeout = fromMillisOrDefault(AppConstants.Security.APP_LOCK_TIMEOUT_MS)

        /**
         * Maps a persisted millisecond value back to a rung.
         *
         * Falls back to [ONE_MINUTE] for anything unrecognised — a value written by an older
         * build, a shorter list, or a tampered preferences file. Failing to the shortest
         * *supported* default rather than the longest keeps an unknown value from silently
         * extending the unlocked window.
         */
        fun fromMillisOrDefault(millis: Long): AppLockTimeout = entries.firstOrNull { it.millis == millis } ?: ONE_MINUTE
    }
}
