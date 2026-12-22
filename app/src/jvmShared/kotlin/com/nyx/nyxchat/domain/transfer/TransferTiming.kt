package com.nyx.nyxchat.domain.transfer

/** The windows of a phone-to-phone transfer that the screens show or wait for. */
object TransferTiming {
    /** How long the QR code lives on the old phone. */
    const val QR_TTL_SECONDS = 120

    /** How long the old phone waits for the new phone to say the import is committed. */
    const val IMPORT_ACK_MILLIS = 120_000L
}
