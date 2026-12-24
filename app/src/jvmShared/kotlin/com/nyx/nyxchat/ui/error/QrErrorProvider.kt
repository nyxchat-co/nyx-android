package com.nyx.nyxchat.ui.error

import com.nyx.nyxchat.ui.inapp.InAppNotifier
import javax.inject.Inject
import javax.inject.Singleton

/** Shows the errors of the QR screen, as [BannerMessage]s: localized copy, never a failure's text. */
interface QrErrorProvider {
    fun showQrError(message: BannerMessage)
}

@Singleton
class QrErrorProviderImpl @Inject constructor(private val notifier: InAppNotifier) : QrErrorProvider {
    override fun showQrError(message: BannerMessage) = notifier.show(message.toNotice())
}
