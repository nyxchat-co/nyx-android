package com.nyx.nyxchat.ui.toroffer

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeText
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.inapp.NyxNotice
import com.nyx.nyxchat.utils.logging.Logger
import kotlin.coroutines.cancellation.CancellationException

/** Runs a change of the privacy level that a tap asked for and says how it failed, rather than end the app. One a lock refused says nothing. */
internal suspend fun InAppNotifier.reportingLevelChange(change: suspend () -> PrivacyLevelResult?) {
    val result = try {
        change()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e.isLockRefusal()) return
        Logger.w("LevelChange", "The privacy level was not changed (${e.javaClass.simpleName})")
        PrivacyLevelResult.FAILED
    }
    val title = when (result) {
        PrivacyLevelResult.NOT_SAVED -> R.string.tor_for_all_not_saved
        PrivacyLevelResult.NOT_CHANGED, PrivacyLevelResult.FAILED -> R.string.tor_for_all_not_changed
        PrivacyLevelResult.BELOW_MAIN -> R.string.tor_offer_main_device
        PrivacyLevelResult.APPLIED, null -> return
    }
    // The banner stands above the login screen too
    show(NyxNotice(NoticeTone.Error, NoticeText(title), isPastPinOnly = true))
}
