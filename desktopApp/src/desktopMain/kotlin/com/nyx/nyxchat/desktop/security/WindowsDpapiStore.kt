package com.nyx.nyxchat.desktop.security

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.Structure.FieldOrder
import com.sun.jna.win32.StdCallLibrary
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * [DeviceSecretStore] as a DPAPI blob in [file], which only this Windows user on this computer can
 * decrypt. Credential Locker adds nothing here and can roam, so the blob stays in the local data
 * directory.
 */
class WindowsDpapiStore(private val file: File) : DeviceSecretStore {
    @FieldOrder("cbData", "pbData")
    class DataBlob() : Structure() {
        @JvmField var cbData: Int = 0

        @JvmField var pbData: Pointer? = null

        constructor(memory: Memory) : this() {
            cbData = memory.size().toInt()
            pbData = memory
        }
    }

    private interface Crypt32 : StdCallLibrary {
        fun CryptProtectData(dataIn: DataBlob, description: String?, entropy: DataBlob?, reserved: Pointer?, prompt: Pointer?, flags: Int, dataOut: DataBlob): Boolean

        fun CryptUnprotectData(dataIn: DataBlob, description: Pointer?, entropy: DataBlob?, reserved: Pointer?, prompt: Pointer?, flags: Int, dataOut: DataBlob): Boolean
    }

    private interface Kernel32 : StdCallLibrary {
        fun LocalFree(memory: Pointer?): Pointer?
    }

    override val available: Boolean = true

    override fun read(): ByteArray? {
        if (!file.isFile) return null
        val sealed = Memory(file.length()).also { it.write(0, file.readBytes(), 0, file.length().toInt()) }
        val out = DataBlob()
        check(CRYPT.CryptUnprotectData(DataBlob(sealed), null, null, null, null, UI_FORBIDDEN, out)) { "DPAPI unprotect failed: ${Native.getLastError()}" }
        return takeOutput(out)
    }

    override fun write(secret: ByteArray) {
        val plain = Memory(secret.size.toLong()).also { it.write(0, secret, 0, secret.size) }
        try {
            val out = DataBlob()
            check(CRYPT.CryptProtectData(DataBlob(plain), null, null, null, null, UI_FORBIDDEN, out)) { "DPAPI protect failed: ${Native.getLastError()}" }
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeBytes(takeOutput(out))
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            plain.clear()
        }
    }

    override fun delete() {
        file.delete()
    }

    /** Copies the blob DPAPI allocated, wipes it and frees it. */
    private fun takeOutput(out: DataBlob): ByteArray {
        val pointer = checkNotNull(out.pbData)
        val bytes = pointer.getByteArray(0, out.cbData)
        pointer.clear(out.cbData.toLong())
        KERNEL.LocalFree(pointer)
        return bytes
    }

    private companion object {
        const val UI_FORBIDDEN = 0x1

        val CRYPT: Crypt32 by lazy { Native.load("crypt32", Crypt32::class.java) }
        val KERNEL: Kernel32 by lazy { Native.load("kernel32", Kernel32::class.java) }
    }
}
