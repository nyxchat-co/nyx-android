package com.nyx.nyxchat.ui.qrgenerate

/**
 * UI state for the QR code generation screen
 */
data class QrGenerateUiState(
    val isLoading: Boolean = false,
    /** The code waits for a connection; nothing has been sent. */
    val isConnecting: Boolean = false,
    val isGeneratingDid: Boolean = false,
    val isGeneratingQrCode: Boolean = false,
    val generatedDid: String = "",
    val qrCodeBitmap: android.graphics.Bitmap? = null,
    val displayDid: String = "", // Shortened version for display
    val showSuccessMessage: Boolean = false,
    val isWebSocketConnected: Boolean = false,
    /** The invite's QR payload, kept for the link. Never logged. */
    val qrData: String = "",
    /**
     * The invite link to hand to the share sheet, once; cleared by [QrGenerateViewModel.onLinkShareHandled].
     * Set only after the code was marked as exported, and for the code that was marked, whatever the
     * screen shows by then.
     */
    val linkToShare: String? = null,
    /** The code is being marked as exported before it leaves: a second tap on a share button waits for it. */
    val isPreparingShare: Boolean = false,
    /** The eight words of the one-time code shown beside the QR code; empty while none is made. Never logged. */
    val wordCode: List<String> = emptyList(),
    val isGeneratingCode: Boolean = false,
    /** The last try at a code failed; the refresh button tries again. */
    val codeFailed: Boolean = false,
    /** The account holds as many live codes as the mediator allows and none can be revoked: the line says to try later, and nothing spins. */
    val codeLimited: Boolean = false,
) {

    /**
     * Whether to show the QR code section (when DID is generated)
     */
    val shouldShowQrCode: Boolean
        get() = generatedDid.isNotEmpty() && qrCodeBitmap != null && !isLoading

    /**
     * Whether to show the loading state
     */
    val shouldShowLoading: Boolean
        get() = isLoading || isGeneratingDid || isGeneratingQrCode

    /**
     * Whether to show error state (when no DID and not loading)
     */
    val shouldShowError: Boolean
        get() = generatedDid.isEmpty() && !shouldShowLoading

    /** The payload and the link stay out of any log. */
    override fun toString(): String = "QrGenerateUiState"
}
