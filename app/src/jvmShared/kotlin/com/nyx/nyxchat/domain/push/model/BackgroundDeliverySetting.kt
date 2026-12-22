package com.nyx.nyxchat.domain.push.model

/**
 * What the phone offers for waking Nyx while it is closed (`docs/protocols/push.md`, "Registration"):
 * the way is chosen from the privacy level, so this only says whether there is one.
 *
 * @property deliveryPossible Google's push works here (the build carries a Firebase configuration and
 *   Google Play services is usable) or a UnifiedPush distributor app is installed
 * @property googlePush what Google's push can do here, for the text that says how notifications arrive
 * @property batteryRestricted the system may freeze Nyx in the background, so a closed app is not
 *   reached
 */
data class BackgroundDeliverySetting(
    val deliveryPossible: Boolean,
    val googlePush: GooglePush,
    val batteryRestricted: Boolean,
)
