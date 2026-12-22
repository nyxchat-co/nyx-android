package com.nyx.nyxchat.domain.push.model

/**
 * A UnifiedPush app the person has not yet answered for: Nyx asks once whether it may wake this
 * phone, and until the answer no push is registered.
 *
 * @property packageName the distributor's package
 * @property label the name the person knows the app by
 * @property googlePush what Google's push can do here, for the text that says what the app is used instead of
 */
data class DistributorConsentRequest(
    val packageName: String,
    val label: String,
    val googlePush: GooglePush,
)
