package com.nyx.nyxchat.domain.tor.usecase

import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.auth.usableOrFalse
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import javax.inject.Inject

/** The one tap of the way back: raises the level to the one left through the offer of Standard. */
class ReturnFromStandardUseCase @Inject constructor(
    private val routes: MediatorRouteRepository,
    private val setPrivacyLevel: SetPrivacyLevelUseCase,
    private val session: SessionUsableCheck,
    private val observeStandardReturn: ObserveStandardReturnUseCase,
) {
    /** Null when nothing was changed: the session is locked, there is no level to go back to, or the level moved meanwhile. */
    suspend operator fun invoke(): PrivacyLevelResult? {
        if (!session.usableOrFalse()) return null
        if (routes.privacyLevel.value != PrivacyLevel.STANDARD) return null
        val level = routes.returnLevel() ?: return null
        var back = false
        try {
            // A raise that fails is put back to Standard by the use case itself: the way back stays
            val result = routes.keepingWayBack(level) { setPrivacyLevel.ifStill(PrivacyLevel.STANDARD, level) }
            back = result == PrivacyLevelResult.APPLIED || result == PrivacyLevelResult.NOT_SAVED
            return result
        } finally {
            // The raise took the row away for its moment: one that failed leaves it due
            if (!back) observeStandardReturn.notGoneBack()
        }
    }
}
