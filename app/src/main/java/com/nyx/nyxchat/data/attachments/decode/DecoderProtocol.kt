package com.nyx.nyxchat.data.attachments.decode

import android.os.IBinder
import android.os.Parcel

/**
 * The wire between the app and [IsolatedImageDecoderService] (`docs/protocols/attachments.md`, "On the device").
 *
 * One request is one one-way Binder transaction, [TRANSACTION_DECODE], carrying a [DecodeRequest]
 * and two pipe ends: the read end of the pipe the app writes the encoded bytes into, and the write
 * end of the pipe the service answers on. The answer is a [ReplyHeader] and, when the decode
 * worked, `width × height × 4` bytes of ARGB_8888 pixels, as `Bitmap.copyPixelsToBuffer` lays
 * them out. A refusal is a status in the header, never an exception across the Binder.
 */
internal object DecoderProtocol {

    /** The interface token of the service's Binder. */
    const val DESCRIPTOR = "com.nyx.nyxchat.data.attachments.decode.IsolatedImageDecoder"

    /** The one transaction: decode one image. */
    const val TRANSACTION_DECODE = IBinder.FIRST_CALL_TRANSACTION
}

internal fun DecodeRequest.writeTo(parcel: Parcel) {
    parcel.writeInt(kind.code)
    parcel.writeInt(format.code)
    parcel.writeInt(targetWidth)
    parcel.writeInt(targetHeight)
}

/** The request in [parcel], or null when it names a kind or format this build does not know. */
internal fun DecodeRequest.Companion.readFrom(parcel: Parcel): DecodeRequest? {
    val kind = DecodeKind.of(parcel.readInt())
    val format = ImageFormat.of(parcel.readInt())
    val targetWidth = parcel.readInt()
    val targetHeight = parcel.readInt()
    return if (kind == null || format == null) null else DecodeRequest(kind, format, targetWidth, targetHeight)
}
