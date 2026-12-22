package com.nyx.nyxchat.ui.theme

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.launch

/** The mouse has no press to show, only a pointer over the element: [hoverTint] over it while it is there. */
internal fun platformIndication(hoverTint: Color): IndicationNodeFactory = HoverIndication(hoverTint)

private data class HoverIndication(private val tint: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = HoverNode(interactionSource, tint)
}

private class HoverNode(private val interactionSource: InteractionSource, private val tint: Color) :
    Modifier.Node(),
    DrawModifierNode {
    private val hovers = mutableSetOf<HoverInteraction.Enter>()

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is HoverInteraction.Enter -> hovers += interaction
                    is HoverInteraction.Exit -> hovers -= interaction.enter
                }
                invalidateDraw()
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (hovers.isNotEmpty()) drawRect(tint)
    }
}
