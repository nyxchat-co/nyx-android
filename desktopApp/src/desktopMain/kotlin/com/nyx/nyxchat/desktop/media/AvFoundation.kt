package com.nyx.nyxchat.desktop.media

import com.sun.jna.Callback
import com.sun.jna.FunctionMapper
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.Structure

/** A `CMTime`, passed by value. */
@Structure.FieldOrder("value", "timescale", "flags", "epoch")
class CMTimeValue(
    @JvmField var value: Long = 0,
    @JvmField var timescale: Int = 1,
    @JvmField var flags: Int = VALID,
    @JvmField var epoch: Long = 0,
) : Structure(),
    Structure.ByValue {
    private companion object {
        const val VALID = 1
    }
}

private fun interface BlockInvoke : Callback {
    fun invoke(block: Pointer?)
}

/**
 * The few calls of AVFoundation that sending a video needs, made through the Objective-C runtime: every `send` overload is
 * `objc_msgSend` with the argument and return types the selector has. Only the plain C types of these selectors are passed by value,
 * and the one `CMTime` of `startSessionAtSourceTime:`; the structs AVFoundation hands back are read through key-value coding.
 */
internal class AvFoundation {
    private interface Runtime : Library {
        fun objc_getClass(name: String): Pointer?

        fun sel_registerName(name: String): Pointer

        fun objc_autoreleasePoolPush(): Pointer

        fun objc_autoreleasePoolPop(pool: Pointer)

        fun send(receiver: Pointer?, selector: Pointer): Pointer?

        fun send(receiver: Pointer?, selector: Pointer, a: Pointer?): Pointer?

        fun send(receiver: Pointer?, selector: Pointer, a: Pointer?, b: Pointer?): Pointer?

        fun send(receiver: Pointer?, selector: Pointer, a: Pointer?, b: Pointer?, c: Pointer?): Pointer?

        fun sendText(receiver: Pointer?, selector: Pointer, a: String): Pointer?

        fun sendInt(receiver: Pointer?, selector: Pointer, a: Int): Pointer?

        fun sendFlag(receiver: Pointer?, selector: Pointer, a: Boolean): Pointer?

        fun sendIndex(receiver: Pointer?, selector: Pointer, a: Long): Pointer?

        fun sendLong(receiver: Pointer?, selector: Pointer): Long

        fun sendByte(receiver: Pointer?, selector: Pointer): Byte

        fun sendByte(receiver: Pointer?, selector: Pointer, a: Pointer?): Byte

        fun sendNothing(receiver: Pointer?, selector: Pointer, a: Pointer?)

        fun sendNothing(receiver: Pointer?, selector: Pointer, buffer: Pointer, size: Long)

        fun sendNothing(receiver: Pointer?, selector: Pointer, a: Boolean)

        fun sendTime(receiver: Pointer?, selector: Pointer, time: CMTimeValue)
    }

    private val runtime: Runtime = Native.load(
        "objc",
        Runtime::class.java,
        mapOf(Library.OPTION_FUNCTION_MAPPER to FunctionMapper { _, method -> if (method.name.startsWith("send")) "objc_msgSend" else method.name }),
    )
    private val selectors = HashMap<String, Pointer>()
    private var finishing: BlockInvoke? = null
    private var block: Memory? = null
    private var blockDescriptor: Memory? = null

    init {
        NativeLibrary.getInstance("AVFoundation")
        NativeLibrary.getInstance("CoreVideo")
    }

    private fun sel(name: String): Pointer = selectors.getOrPut(name) { runtime.sel_registerName(name) }

    fun cls(name: String): Pointer = runtime.objc_getClass(name) ?: error("No class $name")

    /** A global `NSString` constant of AVFoundation or CoreVideo, such as `AVVideoCodecKey`. */
    fun constant(name: String): Pointer = (if (name.startsWith("kCV")) "CoreVideo" else "AVFoundation").let { NativeLibrary.getInstance(it).getGlobalVariableAddress(name).getPointer(0) }

    fun text(value: String): Pointer = checkNotNull(runtime.sendText(cls("NSString"), sel("stringWithUTF8String:"), value))

    fun number(value: Int): Pointer = checkNotNull(runtime.sendInt(cls("NSNumber"), sel("numberWithInt:"), value))

    fun flag(value: Boolean): Pointer = checkNotNull(runtime.sendFlag(cls("NSNumber"), sel("numberWithBool:"), value))

    fun dictionary(vararg entries: Pair<Pointer, Pointer>): Pointer {
        val dictionary = checkNotNull(call(cls("NSMutableDictionary"), "dictionary"))
        entries.forEach { (key, value) -> runtime.send(dictionary, sel("setObject:forKey:"), value, key) }
        return dictionary
    }

    fun fileUrl(path: String): Pointer = checkNotNull(runtime.send(cls("NSURL"), sel("fileURLWithPath:"), text(path)))

    fun call(receiver: Pointer?, selector: String): Pointer? = runtime.send(receiver, sel(selector))

    fun call(receiver: Pointer?, selector: String, a: Pointer?): Pointer? = runtime.send(receiver, sel(selector), a)

    fun call(receiver: Pointer?, selector: String, a: Pointer?, b: Pointer?): Pointer? = runtime.send(receiver, sel(selector), a, b)

    fun call(receiver: Pointer?, selector: String, a: Pointer?, b: Pointer?, c: Pointer?): Pointer? = runtime.send(receiver, sel(selector), a, b, c)

    fun call(receiver: Pointer?, selector: String, a: Boolean) = runtime.sendNothing(receiver, sel(selector), a)

    fun callIndex(receiver: Pointer?, selector: String, index: Long): Pointer? = runtime.sendIndex(receiver, sel(selector), index)

    fun count(receiver: Pointer?, selector: String): Long = runtime.sendLong(receiver, sel(selector))

    fun yes(receiver: Pointer?, selector: String): Boolean = runtime.sendByte(receiver, sel(selector)).toInt() != 0

    fun yes(receiver: Pointer?, selector: String, a: Pointer?): Boolean = runtime.sendByte(receiver, sel(selector), a).toInt() != 0

    fun run(receiver: Pointer?, selector: String, a: Pointer?) = runtime.sendNothing(receiver, sel(selector), a)

    fun startSession(writer: Pointer?, time: CMTimeValue) = runtime.sendTime(writer, sel("startSessionAtSourceTime:"), time)

    /** The bytes of the `NSValue` [boxed], which holds a struct of [size] bytes, as the doubles and the longs they come to. */
    fun unbox(boxed: Pointer?, size: Int): Memory = Memory(size.toLong()).also { runtime.sendNothing(boxed, sel("getValue:size:"), it, size.toLong()) }

    fun value(receiver: Pointer?, key: String): Pointer? = call(receiver, "valueForKey:", text(key))

    fun set(receiver: Pointer?, key: String, value: Pointer?) {
        call(receiver, "setValue:forKey:", value, text(key))
    }

    /** Runs [body] in an autorelease pool of its own, as every thread that sends messages does. */
    fun <T> pooled(body: () -> T): T {
        val pool = runtime.objc_autoreleasePoolPush()
        try {
            return body()
        } finally {
            runtime.objc_autoreleasePoolPop(pool)
        }
    }

    /**
     * `finishWritingWithCompletionHandler:` of [writer] with a global block, and the wait for the handler: the block is a
     * literal of five words with no captured state, so it needs no copy or dispose helper.
     */
    fun finishWriting(writer: Pointer?, waitMs: Long): Boolean {
        val done = java.util.concurrent.CountDownLatch(1)
        val invoke = BlockInvoke { done.countDown() }
        val descriptor = Memory(DESCRIPTOR_BYTES).apply {
            clear()
            setLong(8, BLOCK_BYTES)
        }
        val literal = Memory(BLOCK_BYTES).apply {
            clear()
            setPointer(0, NativeLibrary.getProcess().getGlobalVariableAddress("_NSConcreteGlobalBlock"))
            setInt(8, BLOCK_IS_GLOBAL)
            setPointer(16, com.sun.jna.CallbackReference.getFunctionPointer(invoke))
            setPointer(24, descriptor)
        }
        finishing = invoke
        block = literal
        blockDescriptor = descriptor
        run(writer, "finishWritingWithCompletionHandler:", literal)
        return done.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private companion object {
        const val BLOCK_BYTES = 32L
        const val DESCRIPTOR_BYTES = 16L
        const val BLOCK_IS_GLOBAL = 1 shl 28
    }
}
