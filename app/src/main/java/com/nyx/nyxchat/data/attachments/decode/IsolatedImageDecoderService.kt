package com.nyx.nyxchat.data.attachments.decode

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import androidx.annotation.VisibleForTesting
import java.io.IOException

/**
 * Decodes images and thumbnails that peers sent, in a process of their own
 * (`docs/protocols/attachments.md`, "On the device"). The manifest declares it `android:isolatedProcess="true"`, so that
 * process runs under a fresh isolated uid with no permissions, no access to the app's files and no
 * network, and `android:exported="false"`, so only the app binds it. A decoder bug a crafted image
 * reaches stays there: it cannot read Navia's store or the database, and a crash or a hang ends in
 * a failure the app shows as "Couldn't be opened".
 *
 * The app's `Application` starts in this process too and returns at once ([IsolatedProcess]).
 *
 * **Why a plain [Binder] with one one-way transaction**, not a `Messenger` or AIDL: the request is
 * four ints and two pipe ends, and the answer travels back through the second pipe, so there is no
 * reply parcel and nothing to generate (`aidl` is off in this build). A `Messenger` would need a
 * `replyTo` Messenger, which is a Binder of the app's process handed to the isolated one; here the
 * decoder holds no object of the app at all, only a pipe whose bytes the app checks
 * ([ReplyHeader.failureFor]) before it allocates anything. One transaction is one decode, and
 * one-way transactions to one Binder run one at a time.
 */
class IsolatedImageDecoderService : Service() {

    /** The decoder; tests swap in one that takes the API 26 path. */
    @VisibleForTesting
    internal var engine = ImageDecodeEngine()

    private val binder = object : Binder() {
        init {
            attachInterface(null, DecoderProtocol.DESCRIPTOR)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != DecoderProtocol.TRANSACTION_DECODE) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(DecoderProtocol.DESCRIPTOR)
            val request = DecodeRequest.readFrom(data)
            val input = data.readFileDescriptor()
            val output = data.readFileDescriptor()
            if (input == null || output == null) {
                input?.close()
                output?.close()
                return true
            }
            serve(request, input, output)
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /**
     * Runs one decode: reads [input] to its end or to the kind's cap and closes it, then writes
     * the reply to [output] and closes it. A null [request] (a kind or format this build does not
     * know) is answered with `BAD_REQUEST`. Every refusal is a status in the reply; an app that
     * stopped reading only ends the write.
     */
    internal fun serve(request: DecodeRequest?, input: ParcelFileDescriptor, output: ParcelFileDescriptor) {
        ParcelFileDescriptor.AutoCloseOutputStream(output).use { reply ->
            val outcome = ParcelFileDescriptor.AutoCloseInputStream(input).use { encoded -> engine.decode(request, encoded) }
            try {
                ImageDecodeEngine.writeReply(reply, outcome)
            } catch (e: IOException) {
                // The app closed its end: it timed out or no longer wants the image.
            }
        }
    }
}
