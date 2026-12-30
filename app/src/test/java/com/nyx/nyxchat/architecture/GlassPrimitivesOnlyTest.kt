package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ratchet for the glass of the app: every ring, fill and blur is built by `ui/components/Glass.kt`
 * (`glassRing`, `glassFill`, `sheetPanel`, `grayFill`, `GlassScene`, `GlassBackdrop`), so a button, a badge or a
 * pill cannot frost, tint or border itself by hand and drift from the others.
 *
 * The accent gradient of a bubble or a theme preview is the one use outside it.
 * [MODAL_BLUR_FILES] still blur a sheet's backdrop with `glassBlur`; the entries go with that
 * plumbing, and one that no longer matches fails the second test.
 */
class GlassPrimitivesOnlyTest {

    @Test
    fun `glass is built only by the glass primitives`() {
        val unexpected = LayerSources.scanLayer(LAYER, FORBIDDEN).filter { !it.isAllowed() }

        assertEquals(
            "glass drawn outside ui/components/Glass.kt; use glassRing, glassFill, sheetPanel or grayFill:\n" + unexpected.joinToString("\n"),
            emptyList<SourceReference>(),
            unexpected,
        )
    }

    @Test
    fun `every modal blur entry still matches a real reference`() {
        val found = LayerSources.scanLayer(LAYER, FORBIDDEN).filter { it.name == "glassBlur" }.map { it.path }.toSet()
        val stale = MODAL_BLUR_FILES - found

        assertEquals("modal blur removed from these files; delete the entries:\n" + stale.joinToString("\n"), emptySet<String>(), stale)
    }

    @Test
    fun `the scan sees what it forbids`() {
        val source = """
            package com.nyx.nyxchat.ui.sample

            // accentBrush glassRim in a comment
            fun Sample() {
                Modifier.hazeEffect(state).background(colors.accentBrush).border(0.5.dp, colors.glassRim, shape)
                Modifier.glassBlur(state)
                val haze = rememberHazeState()
                val local = LocalGlassHaze.current
            }
        """.trimIndent()

        assertEquals(
            listOf("hazeEffect", "accentBrush", "glassRim", "glassBlur", "rememberHazeState", "LocalGlassHaze"),
            LayerSources.scan(source, FORBIDDEN).map { it.name },
        )
    }

    private fun SourceReference.isAllowed(): Boolean = path in PRIMITIVE_FILES ||
        (name == "accentBrush" && path in ACCENT_FILES) ||
        (name == "glassBlur" && path in MODAL_BLUR_FILES)

    private companion object {
        const val LAYER = "ui"

        val FORBIDDEN = Regex("""\b(?:accentBrush|glassRim|hazeEffect|glassBlur|rememberHazeState|LocalGlassHaze)\b""")

        /** Where the palette defines the brushes and where the primitives use them. */
        val PRIMITIVE_FILES = setOf("ui/components/Glass.kt", "ui/theme/NyxColors.kt")

        /** The sent bubble and the theme card preview are accent-filled by design, not glass. */
        val ACCENT_FILES = setOf("ui/chat/components/MessageItem.kt", "ui/appearance/ThemeChoiceCards.kt")

        /** Sheets, dialogs, the menus of the desktop window, and the FAB and tab branches that blur under a modal. */
        val MODAL_BLUR_FILES = setOf(
            "ui/chat/components/ExportConfirmationModal.kt",
            "ui/chat/components/LeaveGroupConfirmationModal.kt",
            "ui/chat/components/LinkConfirmModal.kt",
            "ui/chat/components/RemoveGroupMemberConfirmationModal.kt",
            "ui/chat/components/WhistleAttachmentWarningModal.kt",
            "ui/chat/components/WhistleVoiceWarningModal.kt",
            "ui/chats/ChatsScreen.kt",
            "ui/components/BottomNavigation.kt",
            "ui/components/BottomSheetModal.kt",
            "ui/components/ChatMenuModal.kt",
            "ui/components/DeleteConfirmationModal.kt",
            "ui/components/InfoModal.kt",
            "ui/hidden/SecretCodeSheet.kt",
            "ui/invite/InviteLinkConfirmationModal.kt",
            "ui/setup/WelcomeWindow.kt",
            "ui/whistles/WhistlesScreen.kt",
            "ui/whistles/components/CloseWhistleConfirmationModal.kt",
            "ui/whistles/components/ExternalLinkConfirmationModal.kt",
            "ui/window/WindowMenu.kt",
        )
    }
}
