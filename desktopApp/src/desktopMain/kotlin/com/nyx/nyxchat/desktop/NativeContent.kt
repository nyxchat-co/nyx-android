package com.nyx.nyxchat.desktop

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

private const val MACH_O_64 = 0xFEEDFACF.toInt()
private const val MACH_HEADER_BYTES = 32
private const val LC_SEGMENT_64 = 0x19
private const val LC_CODE_SIGNATURE = 0x1D
private const val CODE_SIGNATURE_MAGIC = 0xFADE0CC0.toInt()
private const val PE_SIGNATURE = 0x00004550
private const val PE32 = 0x10B
private const val PE32_PLUS = 0x20B
private const val CERTIFICATE_DIRECTORY = 4

/**
 * SHA-256 of [file] as it was before anyone signed it: jpackage signs the macOS libraries ad hoc and a release build signs them
 * with a Developer ID (Authenticode on Windows), which rewrites the file, so the pin covers everything except the signature.
 * A Mach-O or PE file hashes without its signature, any other file (the ELF libraries) as it is.
 */
internal fun contentSha256(file: File): String {
    val bytes = file.readBytes()
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val length = when {
        bytes.size >= MACH_HEADER_BYTES && buffer.getInt(0) == MACH_O_64 -> blankMachOSignature(bytes, buffer)
        bytes.size >= 0x40 && bytes[0] == 'M'.code.toByte() && bytes[1] == 'Z'.code.toByte() -> blankPeSignature(bytes, buffer)
        else -> bytes.size
    }
    return MessageDigest.getInstance("SHA-256").run {
        update(bytes, 0, length)
        digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * Zeroes what a signature changes in the 64-bit Mach-O [bytes] and returns the length left to hash: the signature command and
 * blob, the command count and size, the sizes of `__LINKEDIT`, and the zero padding before the blob. The blob must be the last
 * thing in the file and look like one, so a forged command cannot hide the tail of the file from the hash.
 */
private fun blankMachOSignature(bytes: ByteArray, buffer: ByteBuffer): Int {
    var end = bytes.size
    var offset = MACH_HEADER_BYTES
    repeat(buffer.getInt(16)) {
        val command = buffer.getInt(offset)
        val size = buffer.getInt(offset + 4)
        check(size >= 8 && offset + size <= bytes.size) { "The Mach-O load commands are malformed" }
        if (command == LC_CODE_SIGNATURE) {
            val start = buffer.getInt(offset + 8)
            val length = buffer.getInt(offset + 12)
            check(start >= offset + size && start.toLong() + length == bytes.size.toLong()) { "The Mach-O signature is not at the end of the file" }
            check(length >= 8 && Integer.reverseBytes(buffer.getInt(start)) == CODE_SIGNATURE_MAGIC && Integer.reverseBytes(buffer.getInt(start + 4)) in 8..length) { "The Mach-O signature is not a code signature" }
            end = start
            bytes.fill(0, offset, offset + size)
        } else if (command == LC_SEGMENT_64 && String(bytes, offset + 8, 16, Charsets.US_ASCII).trimEnd('\u0000') == "__LINKEDIT") {
            buffer.putLong(offset + 32, 0)
            buffer.putLong(offset + 48, 0)
        }
        offset += size
    }
    buffer.putInt(16, 0)
    buffer.putInt(20, 0)
    return withoutTrailingZeros(bytes, end)
}

/** The PE counterpart of [blankMachOSignature]: the Authenticode table at the end of the file, its directory entry and the checksum. */
private fun blankPeSignature(bytes: ByteArray, buffer: ByteBuffer): Int {
    val header = buffer.getInt(0x3C)
    check(header in 0x40..bytes.size - 136 && buffer.getInt(header) == PE_SIGNATURE) { "The PE header is malformed" }
    val optional = header + 24
    val directories = when (buffer.getShort(optional).toInt()) {
        PE32 -> optional + 96
        PE32_PLUS -> optional + 112
        else -> error("The PE optional header is malformed")
    }
    buffer.putInt(optional + 64, 0)
    var end = bytes.size
    val entry = directories + CERTIFICATE_DIRECTORY * 8
    if (buffer.getInt(directories - 4) > CERTIFICATE_DIRECTORY) {
        val start = buffer.getInt(entry)
        val length = buffer.getInt(entry + 4)
        if (length != 0) {
            check(start > 0 && start.toLong() + length == bytes.size.toLong()) { "The PE certificate table is not at the end of the file" }
            end = start
        }
        buffer.putLong(entry, 0)
    }
    return withoutTrailingZeros(bytes, end)
}

private fun withoutTrailingZeros(bytes: ByteArray, end: Int): Int {
    var length = end
    while (length > 0 && bytes[length - 1] == 0.toByte()) length--
    return length
}

/** Run by the build: writes the content hashes of the natives that the pin file at args[1] lists in directory args[0] to args[2]. */
internal object NativePins {
    @JvmStatic
    fun main(args: Array<String>) {
        val (directory, pins, target) = args.map(::File)
        target.parentFile.mkdirs()
        target.writeText(parsePins(pins.readText()).joinToString("\n", postfix = "\n") { (_, name) -> "${contentSha256(File(directory, name))}  $name" })
    }
}
