package com.nyx.nyxchat.domain.tor.usecase

import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.auth.usableOrFalse
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import javax.inject.Inject

/**
 * The one tap of the offer of Standard: the person's own change of the level, as from Settings
 * ([SetPrivacyLevelUseCase]), with the way back stored along with it. Only from Medium.
 */
class SwitchToStandardUseCase @Inject constructor(
    private val routes: MediatorRouteRepository,
    private val setPrivacyLevel: SetPrivacyLevelUseCase,
    private val session: SessionUsableCheck,
    private val observeStandardReturn: ObserveStandardReturnUseCase,
) {
    /** Null when nothing was changed: the session is locked, or the level is no longer Medium. */
    suspend operator fun invoke(): PrivacyLevelResult? {
        if (!session.usableOrFalse()) return null
        val from = routes.privacyLevel.value
        if (from != PrivacyLevel.TOR) return null
        // Before the level moves, so the row is not there the moment there is a way back
        observeStandardReturn.switching()
        return routes.keepingWayBack(from) { setPrivacyLevel.ifStill(from, PrivacyLevel.STANDARD) }
    }
}
