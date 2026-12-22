package com.nyx.nyxchat.desktop.storage

import com.nyx.nyxchat.data.storage.AtomicBytes
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A file replaced whole: the new bytes go to a sibling first and are moved over the old ones. */
class FileAtomicBytes(private val file: File) : AtomicBytes {
    override fun exists(): Boolean = file.exists()

    override fun read(): ByteArray = file.readBytes()

    override fun write(bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val staged = File(file.parentFile, file.name + ".new")
        staged.writeBytes(bytes)
        Files.move(staged.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    override fun delete() {
        file.delete()
        File(file.parentFile, file.name + ".new").delete()
    }
}
