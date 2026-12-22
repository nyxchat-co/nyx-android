package com.nyx.nyxchat.desktop.files

import java.awt.Component
import java.awt.Toolkit
import java.awt.datatransfer.Clipboard
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent

/** Reads the system clipboard for a paste into the composer. */
class ClipboardPaste(private val clipboard: Clipboard = Toolkit.getDefaultToolkit().systemClipboard) {
    /** Files or a picture on the clipboard; text and anything unreadable give an empty list. */
    fun read(): List<IncomingMedia> {
        val contents = try {
            clipboard.getContents(null)
        } catch (e: IllegalStateException) {
            null
        } ?: return emptyList()
        return TransferableMedia.read(contents)
    }
}

/** Makes this component take files and pictures dropped on it and hand them to [onDrop]; a drop of anything else is refused. */
fun Component.acceptMediaDrops(onDrop: (List<IncomingMedia>) -> Unit) {
    dropTarget = DropTarget(
        this,
        DnDConstants.ACTION_COPY,
        object : DropTargetAdapter() {
            override fun drop(event: DropTargetDropEvent) {
                event.acceptDrop(DnDConstants.ACTION_COPY)
                val media = TransferableMedia.read(event.transferable)
                event.dropComplete(media.isNotEmpty())
                if (media.isNotEmpty()) onDrop(media)
            }
        },
        true,
    )
}
