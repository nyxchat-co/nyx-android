package com.nyx.nyxchat.data.attachments.decode

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Binds the decoder service: one [DecoderLink] per bound process. */
internal interface DecoderConnector {
    /** Binds the service and waits until it is connected; null when it cannot be bound. */
    suspend fun connect(): DecoderLink?
}

/** One bound decoder process, as [IsolatedImageDecoder] uses it. */
internal interface DecoderLink {
    /** Completes when the process dies or the binding is lost. */
    val death: Deferred<Unit>

    /**
     * Hands the service one [request] and returns the app's ends of its two pipes.
     *
     * @throws IOException when the service is gone or refuses the transaction
     */
    fun start(request: DecodeRequest): DecodeChannel

    /** Unbinds. The system then ends the isolated process, a decode in it included. */
    fun release()
}

/** The app's ends of one decode's pipes: where the encoded bytes go, and where the reply comes from. */
internal class DecodeChannel(val input: OutputStream, val output: InputStream) : Closeable {
    /** Closes both ends; a failure to close one changes nothing for the decode, so it is dropped. */
    override fun close() {
        listOf(input, output).forEach { end ->
            try {
                end.close()
            } catch (e: IOException) {
                // The service's end is gone already.
            }
        }
    }
}

/** [DecoderConnector] over `bindService`. */
internal class ServiceDecoderConnector(private val context: Context) : DecoderConnector {

    override suspend fun connect(): DecoderLink? = suspendCancellableCoroutine { continuation ->
        val link = BinderDecoderLink(context)
        link.onConnected = { connected ->
            if (!connected) link.release()
            // A caller cancelled after this resume never sees the link, so it is released here.
            if (continuation.isActive) continuation.resume(link.takeIf { connected }) { _, value, _ -> value?.release() }
        }
        continuation.invokeOnCancellation { link.release() }
        val bound = try {
            context.bindService(Intent(context, IsolatedImageDecoderService::class.java), link.connection, Context.BIND_AUTO_CREATE)
        } catch (e: SecurityException) {
            false
        }
        if (!bound) {
            link.release()
            if (continuation.isActive) continuation.resume(null) { _, _, _ -> }
        }
    }
}

/**
 * One binding of the decoder service. [onConnected] hears once whether the service connected;
 * the system calls it on the main thread.
 */
private class BinderDecoderLink(private val context: Context) : DecoderLink {

    override val death = CompletableDeferred<Unit>()

    var onConnected: (Boolean) -> Unit = {}

    private val released = AtomicBoolean(false)

    @Volatile
    private var binder: IBinder? = null

    private val deathRecipient = IBinder.DeathRecipient { death.complete(Unit) }

    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder) {
            try {
                service.linkToDeath(deathRecipient, 0)
            } catch (e: RemoteException) {
                // Already dead.
                death.complete(Unit)
            }
            binder = service
            onConnected(true)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            death.complete(Unit)
        }

        override fun onBindingDied(name: ComponentName?) {
            death.complete(Unit)
            onConnected(false)
        }

        override fun onNullBinding(name: ComponentName?) {
            onConnected(false)
        }
    }

    override fun start(request: DecodeRequest): DecodeChannel {
        val service = binder ?: throw IOException("The decoder is not bound")
        // [0] is the read end, [1] the write end. The service reads input[0] and writes output[1].
        val input = ParcelFileDescriptor.createPipe()
        val output = try {
            ParcelFileDescriptor.createPipe()
        } catch (e: IOException) {
            input.forEach { it.close() }
            throw e
        }
        try {
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(DecoderProtocol.DESCRIPTOR)
                request.writeTo(data)
                data.writeFileDescriptor(input[0].fileDescriptor)
                data.writeFileDescriptor(output[1].fileDescriptor)
                if (!service.transact(DecoderProtocol.TRANSACTION_DECODE, data, null, IBinder.FLAG_ONEWAY)) {
                    throw IOException("The decoder refused the transaction")
                }
            } finally {
                data.recycle()
            }
        } catch (e: Exception) {
            // A dead binder (RemoteException), a refused transaction, or a parcel the platform
            // would not write: no decode started, so the app's ends go too.
            input[1].close()
            output[0].close()
            throw e as? IOException ?: IOException("The decoder did not take the request", e)
        } finally {
            // The service holds its own copies now. Without these closes a dead service would
            // leave the reply pipe open and the app reading it until the timeout.
            input[0].close()
            output[1].close()
        }
        return DecodeChannel(ParcelFileDescriptor.AutoCloseOutputStream(input[1]), ParcelFileDescriptor.AutoCloseInputStream(output[0]))
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        binder?.let { service ->
            try {
                service.unlinkToDeath(deathRecipient, 0)
            } catch (e: NoSuchElementException) {
                // Never linked: the service died before it connected.
            }
        }
        try {
            context.unbindService(connection)
        } catch (e: IllegalArgumentException) {
            // Never bound.
        }
    }
}
