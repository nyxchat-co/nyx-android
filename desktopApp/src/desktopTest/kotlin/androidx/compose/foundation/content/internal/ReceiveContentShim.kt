@file:JvmName("ReceiveContentDragAndDropNode_skikoKt")
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER", "FunctionName")

package androidx.compose.foundation.content.internal

import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTargetModifierNode

/**
 * Stands in for the library's skiko actual, which is a TODO() that throws as soon as a composer takes
 * pasted images. The renders never drop anything, so a node that accepts no drag is enough.
 */
internal fun ReceiveContentDragAndDropNode(
    receiveContentConfiguration: ReceiveContentConfiguration,
    dragAndDropRequestPermission: (DragAndDropEvent) -> Unit,
): DragAndDropTargetModifierNode = DragAndDropTargetModifierNode(
    shouldStartDragAndDrop = { false },
    target = object : DragAndDropTarget {
        override fun onDrop(event: DragAndDropEvent): Boolean = false
    },
)
