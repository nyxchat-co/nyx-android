package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Ratchet for the `ui/` layer rule in the "Layers in practice"
 * section of `ARCHITECTURE.md`: code under `ui/` reaches data through use
 * cases. It names no `com.nyx.nyxchat.data` type (DAOs, `*Impl`, `SecurityManager`, preferences),
 * and no repository interface either, whether cross-cutting (`domain.repository`) or owned by a
 * feature (`domain.invite.repository`), so a ViewModel injects use cases only.
 *
 * [LayerSources] reads the sources as text: an `import`, a fully-qualified name in the code and a
 * string literal all count, a comment does not.
 *
 * [ALLOWED] tolerates a known leak until its fix lands, as `"ui/<path> -> <qualified name>"`. It is
 * empty: the last leaks (`AppViewModel` on `SecurityManager` and `SecurityPreferences`,
 * `SecurityWarningDialog` on `SecurityManager`, `QrScanViewModel` on `NaviaRepository`) moved onto
 * `DeviceIntegrityRepository` and `GeneratePairwiseDidUseCase`. An entry that no
 * longer matches anything fails as well, so the list only ever shrinks.
 *
 * When this fails, give the screen a use case in `domain/<feature>/usecase/` over a repository
 * interface, and map any data type onto a domain model on the data side of that interface, the
 * way `DeviceIntegrityRepositoryImpl` maps `SecurityManager.SecurityState` onto `DeviceIntegrity`.
 */
class UiLayerImportsTest {

    @Test
    fun `ui depends on no data type and no repository`() {
        val unexpected = LayerSources.scanLayer(LAYER, FORBIDDEN).filter { it.allowKey !in ALLOWED }

        assertEquals(
            "ui/ reaches past the use cases:\n" + unexpected.joinToString("\n"),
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
    fun `the scan reads the real ui tree`() {
        val root = LayerSources.layerRoots(LAYER)
        val sources = LayerSources.sources(LAYER)

        assertTrue("expected ui/MainActivity.kt under $root", root.any { File(it, "MainActivity.kt").isFile })
        assertTrue("found only ${sources.size} sources under $root", sources.size >= MIN_UI_SOURCES)
    }

    @Test
    fun `data types and repositories count while use cases, models and look-alike packages do not`() {
        val source = """
            package com.nyx.nyxchat.ui.sample

            import com.nyx.nyxchat.data.security.SecurityManager
            import com.nyx.nyxchat.domain.repository.NaviaRepository
            import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
            import com.nyx.nyxchat.domain.security.usecase.CheckDeviceIntegrityUseCase
            import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
            import com.nyx.nyxchat.database.Lookalike
            import com.nyx.nyxchat.domain.repositoryish.Lookalike
            import com.nyx.nyxchat.data.local.*

            /**
             * See [com.nyx.nyxchat.data.security.SecurityManager].
             */
            class Sample(
                private val prefs: com.nyx.nyxchat.data.local.preferences.SecurityPreferences, // com.nyx.nyxchat.data.Ignored
            )
        """.trimIndent()

        assertEquals(
            listOf(
                3 to "com.nyx.nyxchat.data.security.SecurityManager",
                4 to "com.nyx.nyxchat.domain.repository.NaviaRepository",
                5 to "com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository",
                10 to "com.nyx.nyxchat.data.local.*",
                16 to "com.nyx.nyxchat.data.local.preferences.SecurityPreferences",
            ),
            LayerSources.scan(source, FORBIDDEN).map { it.line to it.name },
        )
    }

    private companion object {
        const val LAYER = "ui"

        /** Known leaks, as "ui/<path> -> <qualified name>". Keep it empty; see the class KDoc. */
        val ALLOWED: Set<String> = emptySet()

        /** 148 today: far enough below that routine deletions pass, close enough to catch a wrong root. */
        const val MIN_UI_SOURCES = 100

        /**
         * `com.nyx.nyxchat.data`, or a `repository` package anywhere under `com.nyx.nyxchat.domain`,
         * followed by at least one more segment, so `com.nyx.nyxchat.database` and a
         * `domain.repositoryish` package stay clear.
         */
        val FORBIDDEN = Regex("""\bcom\.nyx\.nyxchat\.(?:data|domain(?:\.[A-Za-z_][A-Za-z0-9_]*)*?\.repository)(?:\.(?:[A-Za-z_][A-Za-z0-9_]*|\*))+""")
    }
}
