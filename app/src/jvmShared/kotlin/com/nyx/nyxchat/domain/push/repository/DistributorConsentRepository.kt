package com.nyx.nyxchat.domain.push.repository

import com.nyx.nyxchat.domain.push.model.DistributorConsentRequest
import kotlinx.coroutines.flow.StateFlow

/**
 * The one question a UnifiedPush app asks of the person (`docs/protocols/push.md`, "Registration"):
 * whether it may wake this phone instead of Google. Nyx never picks an installed app on its own.
 */
interface DistributorConsentRepository {
    /** The app waiting for an answer, or null; at Standard with Google nothing is ever asked. */
    val request: StateFlow<DistributorConsentRequest?>

    /** Stores [packageName] with its current signing certificate as approved and selects it. */
    suspend fun approve(packageName: String)

    /** Turns [packageName] down; the privacy level's normal rule then applies. */
    suspend fun decline(packageName: String)
}
