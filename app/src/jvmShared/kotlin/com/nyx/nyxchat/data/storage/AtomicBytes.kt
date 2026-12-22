package com.nyx.nyxchat.data.storage

/** A file that is only ever replaced whole: a write that fails leaves the bytes that were there. */
interface AtomicBytes {
    fun exists(): Boolean

    /** @throws java.io.FileNotFoundException when nothing was written yet */
    fun read(): ByteArray

    fun write(bytes: ByteArray)

    fun delete()
}
