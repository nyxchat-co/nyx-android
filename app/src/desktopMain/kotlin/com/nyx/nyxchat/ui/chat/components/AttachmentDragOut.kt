package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draganddrop.DragAndDropTransferAction
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.DragAndDropTransferable
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentUi
import java.awt.datatransfer.Transferable

/** A drag of an attachment out of the window: [transferable] hands over the file when it is dropped, and [finish] ends the drag. */
class AttachmentDrag(val transferable: Transferable, val finish: () -> Unit)

/** Starts the drag of an attachment. The decrypted file is written as the drag starts and stays until the next drag or the next start of the app. */
fun interface AttachmentDragSource {
    fun begin(attachmentId: String): AttachmentDrag
}

val LocalAttachmentDragSource = staticCompositionLocalOf<AttachmentDragSource?> { null }

/** The largest attachment dragged out of the window; a bigger one is saved through the save dialog of the export menu. */
private const val MAX_DRAG_BYTES = 64L * 1024 * 1024

/** Lets the item be dragged out of the window to the system, where a drop saves it, when it can be exported and is not larger than [MAX_DRAG_BYTES]. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.attachmentDragOut(item: AttachmentUi): Modifier = if (AttachmentAction.EXPORT !in item.actions || item.size > MAX_DRAG_BYTES) {
    this
} else {
    then(
        Modifier.composed {
            val source = LocalAttachmentDragSource.current
            if (source == null) {
                Modifier
            } else {
                Modifier.dragAndDropSource {
                    val drag = source.begin(item.id)
                    DragAndDropTransferData(
                        transferable = DragAndDropTransferable(drag.transferable),
                        supportedActions = listOf(DragAndDropTransferAction.Copy),
                        onTransferCompleted = { drag.finish() },
                    )
                }
            }
        },
    )
}
