package com.nyx.nyxchat.ui.platform

import com.nyx.nyxchat.utils.logging.Logger
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.Structure
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/** Where the system stands on letting Nyx capture a device: [NOT_DETERMINED] is a question it has yet to ask the person. */
enum class MediaAccess { GRANTED, NOT_DETERMINED, DENIED }

/** `AVAuthorizationStatus`: 0 not determined, 1 restricted, 2 denied, 3 authorized; a restriction is a refusal the person cannot lift here. */
internal fun mediaAccessOf(authorizationStatus: Long): MediaAccess = when (authorizationStatus) {
    0L -> MediaAccess.NOT_DETERMINED
    3L -> MediaAccess.GRANTED
    else -> MediaAccess.DENIED
}

/** The macOS answer for the microphone and the camera, from `AVCaptureDevice`. Every other system lets Nyx capture and reports a failure when it does not. */
internal object MacCaptureAccess {
    private const val TAG = "MacCaptureAccess"
    private const val FRAMEWORK = "/System/Library/Frameworks/AVFoundation.framework/AVFoundation"
    private const val BLOCK_IS_GLOBAL = 0x10000000
    private const val BLOCK_SIZE = 32L

    private interface Messages : Library {
        fun objc_getClass(name: String): Pointer?

        fun sel_registerName(name: String): Pointer

        fun objc_msgSend(receiver: Pointer, selector: Pointer, text: String): Pointer?

        fun objc_msgSend(receiver: Pointer, selector: Pointer, mediaType: Pointer, handler: Pointer)
    }

    private interface StatusMessage : Library {
        fun objc_msgSend(receiver: Pointer, selector: Pointer, mediaType: Pointer): Long
    }

    fun interface Completion : Callback {
        fun invoke(block: Pointer?, granted: Byte)
    }

    @Structure.FieldOrder("reserved", "size")
    class Descriptor : Structure() {
        @JvmField var reserved: Long = 0

        @JvmField var size: Long = BLOCK_SIZE
    }

    @Structure.FieldOrder("isa", "flags", "reserved", "invoke", "descriptor")
    class Block : Structure() {
        @JvmField var isa: Pointer? = null

        @JvmField var flags: Int = 0

        @JvmField var reserved: Int = 0

        @JvmField var invoke: Completion? = null

        @JvmField var descriptor: Pointer? = null

        val description = Descriptor().also { it.write() }

        init {
            descriptor = description.pointer
        }
    }

    private val inFlight = ConcurrentHashMap.newKeySet<Block>()

    private fun mediaType(microphone: Boolean) = if (microphone) "soun" else "vide"

    fun status(microphone: Boolean): MediaAccess = try {
        NativeLibrary.getInstance(FRAMEWORK)
        val objc = Native.load("objc", Messages::class.java)
        val device = checkNotNull(objc.objc_getClass("AVCaptureDevice"))
        val type = nsString(objc, mediaType(microphone))
        mediaAccessOf(Native.load("objc", StatusMessage::class.java).objc_msgSend(device, objc.sel_registerName("authorizationStatusForMediaType:"), type))
    } catch (e: LinkageError) {
        MediaAccess.GRANTED
    } catch (e: RuntimeException) {
        Logger.w(TAG, "The capture status was not read: ${e.javaClass.simpleName}")
        MediaAccess.GRANTED
    }

    /** Asks the system to show its question and waits for the answer. */
    suspend fun request(microphone: Boolean): Boolean = suspendCancellableCoroutine { answer ->
        try {
            val objc = Native.load("objc", Messages::class.java)
            val device = checkNotNull(objc.objc_getClass("AVCaptureDevice"))
            val block = Block()
            block.isa = NativeLibrary.getInstance("System").getGlobalVariableAddress("_NSConcreteGlobalBlock")
            block.flags = BLOCK_IS_GLOBAL
            block.invoke = Completion { _, granted ->
                inFlight.remove(block)
                answer.resume(granted != 0.toByte())
            }
            block.write()
            inFlight += block
            objc.objc_msgSend(device, objc.sel_registerName("requestAccessForMediaType:completionHandler:"), nsString(objc, mediaType(microphone)), block.pointer)
        } catch (e: LinkageError) {
            answer.resume(true)
        } catch (e: RuntimeException) {
            Logger.w(TAG, "The capture question was not asked: ${e.javaClass.simpleName}")
            answer.resume(false)
        }
    }

    private fun nsString(objc: Messages, text: String): Pointer = checkNotNull(objc.objc_msgSend(checkNotNull(objc.objc_getClass("NSString")), objc.sel_registerName("stringWithUTF8String:"), text))
}
