package com.nyx.nyxchat.data.storage

import android.util.AtomicFile
import java.io.File

class AndroidAtomicBytes(file: File) : AtomicBytes {
    private val atomic = AtomicFile(file)

    override fun exists() = atomic.baseFile.exists()

    override fun read(): ByteArray = atomic.readFully()

    override fun write(bytes: ByteArray) {
        val out = atomic.startWrite()
        try {
            out.write(bytes)
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
            throw e
        }
    }

    override fun delete() = atomic.delete()
}
