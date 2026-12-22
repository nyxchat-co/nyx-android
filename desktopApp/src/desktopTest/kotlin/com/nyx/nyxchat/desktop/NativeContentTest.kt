package com.nyx.nyxchat.desktop

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class NativeContentTest {
    private val directory = Files.createTempDirectory("content").toFile()
    private val code = ByteArray(300) { (it * 7).toByte() }

    private fun hash(bytes: ByteArray) = contentSha256(File(directory, "library").apply { writeBytes(bytes) })

    private fun little(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun codeSignature(length: Int, seed: Int) = ByteBuffer.allocate(length).apply {
        putInt(0xFADE0CC0.toInt()).putInt(length)
        while (hasRemaining()) put((seed + position()).toByte())
    }.array()

    private fun segment(buffer: ByteBuffer, name: String, offset: Int, size: Int) {
        buffer.putInt(0x19).putInt(72).put(name.toByteArray().copyOf(16)).putLong(offset.toLong()).putLong(size.toLong()).putLong(offset.toLong()).putLong(size.toLong())
        buffer.position(buffer.position() + 16)
    }

    private fun machO(code: ByteArray, signature: ByteArray?, signatureCommandStart: Int? = null): ByteArray {
        val linkedit = ByteArray(24) { 7 }
        val body = 512 + code.size
        val signatureStart = (body + linkedit.size + 15) / 16 * 16
        val file = little(if (signature == null) body + linkedit.size else signatureStart + signature.size)
        file.putInt(0xFEEDFACF.toInt()).putInt(0x0100000C).putInt(0).putInt(6).putInt(if (signature == null) 2 else 3).putInt(if (signature == null) 144 else 160).putInt(0).putInt(0)
        segment(file, "__TEXT", 0, body)
        segment(file, "__LINKEDIT", body, linkedit.size + (signature?.size ?: 0))
        if (signature != null) file.putInt(0x1D).putInt(16).putInt(signatureCommandStart ?: signatureStart).putInt(signature.size)
        file.position(512).put(code).put(linkedit)
        if (signature != null) file.position(signatureStart).put(signature)
        return file.array()
    }

    private fun pe(code: ByteArray, certificate: ByteArray?, checksum: Int): ByteArray {
        val header = little(0x200)
        header.putShort(0, 0x5A4D).putInt(0x3C, 0x80).putInt(0x80, 0x00004550)
        val optional = 0x80 + 24
        header.putShort(optional, 0x20B.toShort()).putInt(optional + 64, checksum).putInt(optional + 108, 16)
        val unsigned = header.array() + code
        if (certificate == null) return unsigned
        val start = (unsigned.size + 7) / 8 * 8
        val signed = unsigned.copyOf(start) + certificate
        ByteBuffer.wrap(signed).order(ByteOrder.LITTLE_ENDIAN).putInt(optional + 112 + 32, start).putInt(optional + 112 + 36, certificate.size)
        return signed
    }

    @Test
    fun `a Mach-O hashes the same signed, re-signed and unsigned`() {
        val unsigned = hash(machO(code, null))
        assertEquals(unsigned, hash(machO(code, codeSignature(200, 1))))
        assertEquals(unsigned, hash(machO(code, codeSignature(4096, 9))))
    }

    @Test
    fun `a changed Mach-O fails whether it is signed or not`() {
        val changed = code.copyOf().also { it[10] = 1 }
        val original = hash(machO(code, codeSignature(200, 1)))
        assertNotEquals(original, hash(machO(changed, codeSignature(200, 1))))
        assertNotEquals(original, hash(machO(changed, null)))
    }

    @Test
    fun `a Mach-O with bytes after its signature is refused`() {
        assertFailsWith<IllegalStateException> { hash(machO(code, codeSignature(200, 1)) + ByteArray(16) { 1 }) }
    }

    @Test
    fun `a Mach-O signature command that hides the end of the file is refused`() {
        assertFailsWith<IllegalStateException> { hash(machO(code, codeSignature(200, 1), signatureCommandStart = 700)) }
    }

    @Test
    fun `a PE hashes the same signed, with another checksum and unsigned`() {
        val unsigned = hash(pe(code, null, 0))
        assertEquals(unsigned, hash(pe(code, ByteArray(1000) { 5 }, 0x1234)))
        assertEquals(unsigned, hash(pe(code, ByteArray(24) { 9 }, 0x9999)))
    }

    @Test
    fun `a changed PE fails whether it is signed or not`() {
        val changed = code.copyOf().also { it[10] = 1 }
        val original = hash(pe(code, ByteArray(1000) { 5 }, 1))
        assertNotEquals(original, hash(pe(changed, ByteArray(1000) { 5 }, 1)))
        assertNotEquals(original, hash(pe(changed, null, 1)))
    }

    @Test
    fun `any other file hashes as it is`() {
        assertNotEquals(hash(code), hash(code + byteArrayOf(0)))
    }
}
