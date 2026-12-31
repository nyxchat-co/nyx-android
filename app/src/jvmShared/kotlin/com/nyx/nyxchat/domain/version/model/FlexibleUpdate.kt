package com.nyx.nyxchat.domain.version.model

/**
 * Where a build Play lists as newer, and that the mediator still takes, stands. Every state but
 * [None] names the version code Play lists, which the dismissal is remembered against.
 */
sealed interface FlexibleUpdate {

    /** Play lists no newer build for this install, or could not be asked. */
    data object None : FlexibleUpdate

    /** Play lists [versionCode] and allows a flexible update for it. */
    data class Available(val versionCode: Int) : FlexibleUpdate

    /** Play is downloading [versionCode] in the background. */
    data class Downloading(val versionCode: Int) : FlexibleUpdate

    /** [versionCode] is downloaded; installing it restarts the app. */
    data class Downloaded(val versionCode: Int) : FlexibleUpdate
}

/** The version code Play lists, or null for [FlexibleUpdate.None]. */
val FlexibleUpdate.listedVersionCode: Int?
    get() = when (this) {
        FlexibleUpdate.None -> null
        is FlexibleUpdate.Available -> versionCode
        is FlexibleUpdate.Downloading -> versionCode
        is FlexibleUpdate.Downloaded -> versionCode
    }

/**
 * What the banner shows of this update: nothing while the mediator refuses the build, since the required update wins, and
 * nothing for a version the user dismissed, unless the update is [urgent].
 */
fun FlexibleUpdate.onBanner(required: Boolean, dismissedVersionCode: Int, urgent: Boolean): FlexibleUpdate {
    val code = listedVersionCode
    val dismissed = !urgent && code != null && code <= dismissedVersionCode
    return if (required || code == null || dismissed) FlexibleUpdate.None else this
}
