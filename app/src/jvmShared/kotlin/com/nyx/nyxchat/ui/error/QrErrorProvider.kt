package com.nyx.nyxchat.ui.error

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Provider for QR-related error messages that should be shown in the global banner.
 * Separate from ErrorHandler to avoid circular dependencies with AppViewModel.
 *
 * A message is a [BannerMessage], so the banner shows localized copy and never a failure's text.
 */
interface QrErrorProvider {
    val qrErrors: Flow<BannerMessage>
    fun showQrError(message: BannerMessage)
}

@Singleton
class QrErrorProviderImpl @Inject constructor() : QrErrorProvider {
    private val _qrErrors = Channel<BannerMessage>(Channel.BUFFERED)
    override val qrErrors: Flow<BannerMessage> = _qrErrors.receiveAsFlow()

    override fun showQrError(message: BannerMessage) {
        _qrErrors.trySend(message)
    }
}
