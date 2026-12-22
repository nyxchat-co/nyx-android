package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Ratchet for the `domain/` layer rule in the "Layers in practice"
 * section of `ARCHITECTURE.md`: code under
 * `domain/` depends on neither `data/` nor `ui/`, and pulls in no Compose or Lifecycle types.
 *
 * [LayerSources] reads the sources as text. An `import` of `com.nyx.nyxchat.data`,
 * `com.nyx.nyxchat.ui`, `androidx.compose` or `androidx.lifecycle` counts, and so does a
 * fully-qualified name from one of them anywhere else in the code or in a string literal; a
 * comment does not. The lexer's own cases are pinned here, since this was the first ratchet to
 * use it.
 *
 * [ALLOWED] tolerates a known leak until its fix lands, as `"domain/<path> -> <qualified name>"`.
 * It is empty: the last two leaks (`GetStartDestinationUseCase` importing `ui.Destinations`,
 * `IncomingInvitationHandler` importing `ui.modal.GlobalModalManager`) were fixed.
 * An entry that no longer matches anything fails as well, so the list only ever shrinks.
 *
 * When this fails, give the domain a type of its own and let the outer layer adapt to it: a port
 * interface implemented in `ui/` or `data/` and bound in `di/`, the way `InvitationPrompter` is, or a
 * domain model that `ui/` maps to its own type, the way `StartDestination` is.
 *
 * The other layer rules have ratchets of their own: [UiLayerImportsTest] keeps `ui/` off `data/`
 * and off repository interfaces, and [DataLayerImportsTest] keeps `data/` off use cases.
 *
 * Follow-ups inside `domain/` that this check leaves out, each for its own PR:
 * - `@com.nyx.nyxchat.di.WebSocketScope` on two constructors;
 * - `android.graphics.Bitmap` in four files;
 * - `uniffi.navia_core.DidCommMessage` in `NaviaRepository`.
 */
class DomainLayerImportsTest {

    @Test
    fun `domain depends on no other layer and no Compose or Lifecycle`() {
        val unexpected = LayerSources.scanLayer(LAYER, FORBIDDEN).filter { it.allowKey !in ALLOWED }

        assertEquals(
            "domain/ reaches into another layer:\n" + unexpected.joinToString("\n"),
            emptyList<SourceReference>(),
            unexpected,
        )
    }

    @Test
    fun `every allowlist entry still matches a real reference`() {
        val found = LayerSources.scanLayer(LAYER, FORBIDDEN).map { it.allowKey }.toSet()
        val stale = ALLOWED.filter { it !in found }

        assertEquals("fixed leaks still on the allowlist; delete them:\n" + stale.joinToString("\n"), emptyList<String>(), stale)
    }

    @Test
    fun `the scan reads the real domain tree`() {
        val root = LayerSources.layerRoots(LAYER)
        val sources = LayerSources.sources(LAYER)

        assertTrue("expected domain/UseCase.kt under $root", root.any { File(it, "UseCase.kt").isFile })
        assertTrue("found only ${sources.size} sources under $root", sources.size >= MIN_DOMAIN_SOURCES)
    }

    @Test
    fun `imports and qualified references count while comments and look-alike packages do not`() {
        val source = """
            package com.nyx.nyxchat.domain.sample

            import com.nyx.nyxchat.data.local.preferences.UserPreferences
            import com.nyx.nyxchat.ui.Destinations as Routes
            import com.nyx.nyxchat.domain.model.User
            import com.nyx.nyxchat.database.Lookalike
            import androidx.lifecycle.ViewModel
            import com.nyx.nyxchat.ui.theme.*

            /**
             * See [com.nyx.nyxchat.ui.security.AppLockObserver].
             */
            class Sample(
                private val modals: com.nyx.nyxchat.ui.modal.GlobalModalManager, // com.nyx.nyxchat.data.Ignored
            )
        """.trimIndent()

        assertEquals(
            listOf(
                3 to "com.nyx.nyxchat.data.local.preferences.UserPreferences",
                4 to "com.nyx.nyxchat.ui.Destinations",
                7 to "androidx.lifecycle.ViewModel",
                8 to "com.nyx.nyxchat.ui.theme.*",
                14 to "com.nyx.nyxchat.ui.modal.GlobalModalManager",
            ),
            forbiddenReferences(source).map { it.line to it.name },
        )
        assertEquals(
            listOf("import", "import", "import", "import", "reference"),
            forbiddenReferences(source).map { it.kind },
        )
    }

    @Test
    fun `string literals count while comment markers inside them open no comment`() {
        val source = listOf(
            "val mime = \"image/*\"",
            "val url = \"https://example.org\"; val a: com.nyx.nyxchat.ui.A? = null",
            "val byName = Class.forName(\"com.nyx.nyxchat.data.Reflected\")",
            "/* outer /* com.nyx.nyxchat.ui.Nested */ still a comment com.nyx.nyxchat.ui.Hidden */",
            "val t = \"\${if (flag) \"x\" else \"y\"} // text\"; val b: com.nyx.nyxchat.data.B? = null",
            "val c = '\"'; val d: com.nyx.nyxchat.ui.C? = null",
            "val raw = \"\"\" /* \"\"\"; val e: com.nyx.nyxchat.ui.D? = null",
            "val esc = \"\\\" /* \"; val f: com.nyx.nyxchat.ui.E? = null",
        ).joinToString("\n")

        assertEquals(listOf(2, 3, 5, 6, 7, 8), forbiddenReferences(source).map { it.line })
    }

    private companion object {
        const val LAYER = "domain"

        /** Known leaks, as "domain/<path> -> <qualified name>". Keep it empty; see the class KDoc. */
        val ALLOWED: Set<String> = emptySet()

        /** 151 today: far enough below that routine deletions pass, close enough to catch a wrong root. */
        const val MIN_DOMAIN_SOURCES = 100

        /** A forbidden package followed by at least one more segment, so `com.nyx.nyxchat.database` stays clear. */
        val FORBIDDEN = Regex("""\b(?:com\.nyx\.nyxchat\.(?:data|ui)|androidx\.(?:compose|lifecycle))(?:\.(?:[A-Za-z_][A-Za-z0-9_]*|\*))+""")

        fun forbiddenReferences(source: String): List<SourceReference> = LayerSources.scan(source, FORBIDDEN)
    }
}
