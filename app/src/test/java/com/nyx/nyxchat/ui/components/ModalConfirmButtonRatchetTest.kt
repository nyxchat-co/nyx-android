package com.nyx.nyxchat.ui.components

import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The confirming button of a modal, dialog or sheet is a [GlassButton], so it carries the glass
 * ring. A Material button or a hand-drawn content-coloured pill in one is a primary button without it.
 */
class ModalConfirmButtonRatchetTest {
    @Test
    fun `no modal draws its confirm button by hand`() {
        val modals = LayerSources.sources("").asSequence()
            .filter { it.isFile && it.extension == "kt" && MODAL_NAME.containsMatchIn(it.name) }
            .toList()
        assertTrue("no modal sources found from ${File(".").absolutePath}", modals.size > 10)

        val offenders = modals.filter { it.name !in NOT_BUTTONS }.filter { HAND_DRAWN.containsMatchIn(LayerSources.blankComments(it.readText())) }.map { it.name }
        assertTrue("modal buttons not drawn by GlassButton:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    @Test
    fun `the scan matches each hand-drawn button and spares the glass one`() {
        listOf("Button(onClick = a)", "OutlinedButton(onClick = a)", ".background(NyxTheme.colors.content, shape)").forEach {
            assertTrue("$it is not matched", HAND_DRAWN.containsMatchIn(it))
        }
        assertTrue(!HAND_DRAWN.containsMatchIn("GlassButton(text = t)"))
        assertTrue(!HAND_DRAWN.containsMatchIn("IconButton(onClick = a)"))
    }

    private companion object {
        /** The emoji picker's tab underline is a content-coloured bar, not a button. */
        val NOT_BUTTONS = setOf("ReactionPickerSheet.kt")
        val MODAL_NAME = Regex("(Modal|Dialog|Sheet)")
        val HAND_DRAWN = Regex("""(?<![A-Za-z])(Outlined)?Button\(|\.background\(\s*NyxTheme\.colors\.content,""")
    }
}
