package com.nyx.nyxchat.domain.invite

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one verification link waiting for the user to confirm it, in memory only: the link as it
 * was opened, for `VerifyLinkCodec` to read again when the sheet is shown.
 *
 * It lives and dies with the process, like [PendingInviteStore]: nothing of it reaches disk, a log
 * or a saved state, and it survives the PIN, so a link opened while the app is locked waits here
 * until the sheet can be shown. An entry older than [TTL_NANOS] is forgotten, and a newer [offer]
 * replaces it.
 */
@Singleton
class PendingVerifyLinkStore internal constructor(
    private val nanoTime: () -> Long,
) {
    @Inject
    constructor() : this(System::nanoTime)

    private class Pending(val link: String, val offeredAtNanos: Long)

    private val state = MutableStateFlow<Pending?>(null)

    /** The link waiting to be confirmed, or null. */
    val awaiting: Flow<String?> = state.map { pending ->
        pending?.link?.takeIf { nanoTime() - pending.offeredAtNanos <= TTL_NANOS }
    }.distinctUntilChanged()

    /** Replaces whatever waited with [link]. */
    fun offer(link: String) {
        state.value = Pending(link, nanoTime())
    }

    /** The user answered, or went away. */
    fun cancel() {
        state.value = null
    }

    companion object {
        /** One hour. */
        const val TTL_NANOS = 3_600_000_000_000L
    }
}
