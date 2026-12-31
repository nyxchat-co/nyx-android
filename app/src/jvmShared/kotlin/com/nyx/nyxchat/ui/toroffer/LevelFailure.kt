package com.nyx.nyxchat.ui.toroffer

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult
import com.nyx.nyxchat.ui.inapp.InAppNotifier

/** Says what a change of the level made outside Settings did not do, in the words Settings uses. */
internal fun InAppNotifier.levelFailure(result: PrivacyLevelResult?) {
    when (result) {
        null, PrivacyLevelResult.APPLIED -> Unit
        PrivacyLevelResult.NOT_SAVED -> error(R.string.tor_for_all_not_saved)
        PrivacyLevelResult.NOT_CHANGED, PrivacyLevelResult.FAILED -> error(R.string.tor_for_all_not_changed)
    }
}
