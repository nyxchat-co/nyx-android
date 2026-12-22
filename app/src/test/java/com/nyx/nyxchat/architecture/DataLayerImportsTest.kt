package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Ratchet for the data side of the "Layers in practice" section of
 * `ARCHITECTURE.md`: use cases call repositories, never the other way round.
 * Code under `data/` names no type from a `usecase` package anywhere under `com.nyx.nyxchat.domain`;
 * a repository that needs what a use case reads injects that use case's repository instead, the
 * way `InviteRepositoryImpl` reads the profile from `UserRepository` rather than through
 * `GetUserProfileUseCase`.
 *
 * [LayerSources] reads the sources as text: an `import`, a fully-qualified name in the code and a
 * string literal all count, a comment does not.
 *
 * [ALLOWED] tolerates a known leak until its fix lands, as `"data/<path> -> <qualified name>"`. It
 * is empty: the last leaks moved onto repositories (`InviteRepositoryImpl` and
 * `WhistleRepositoryImpl` onto `MessageRepository.createConversation`, `InviteRepositoryImpl` onto
 * `UserRepository`, `WebSocketManager` onto `MediatorDidRepository.getOwnMediatorDid`) and moved the
 * PIN attempt type that `SecurityRepository` returns out of `GetPinAttemptInfoUseCase` into
 * `domain/auth/model/PinAttemptInfo`. An entry that no longer matches anything fails as well, so the
 * list only ever shrinks.
 *
 * When this fails, call the repository the use case wraps. When a repository interface returns a
 * type declared inside a use case, move that type to the feature's `model` package.
 */
class DataLayerImportsTest {

    @Test
    fun `data depends on no use case`() {
        val unexpected = LayerSources.scanLayer(LAYER, FORBIDDEN).filter { it.allowKey !in ALLOWED }

        assertEquals(
            "data/ depends on a use case:\n" + unexpected.joinToString("\n"),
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
    fun `the scan reads the real data tree`() {
        val root = LayerSources.layerRoots(LAYER)
        val sources = LayerSources.sources(LAYER)

        assertTrue("expected data/repository/ under $root", root.any { File(it, "repository").isDirectory })
        assertTrue("found only ${sources.size} sources under $root", sources.size >= MIN_DATA_SOURCES)
    }

    @Test
    fun `use cases count while repositories, models and look-alike packages do not`() {
        val source = """
            package com.nyx.nyxchat.data.sample

            import com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase
            import com.nyx.nyxchat.domain.usecase.LegacyUseCase
            import com.nyx.nyxchat.domain.repository.UserRepository
            import com.nyx.nyxchat.domain.model.User
            import com.nyx.nyxchat.domain.UseCase
            import com.nyx.nyxchat.domain.usecases.Lookalike

            /**
             * Reads what [com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase] reads.
             */
            class Sample(
                private val create: com.nyx.nyxchat.domain.conversation.usecase.CreateConversationUseCase,
            ) {
                fun name(result: Any) = (result as com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase.Result.Success).user
            }
        """.trimIndent()

        assertEquals(
            listOf(
                3 to "com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase",
                4 to "com.nyx.nyxchat.domain.usecase.LegacyUseCase",
                14 to "com.nyx.nyxchat.domain.conversation.usecase.CreateConversationUseCase",
                16 to "com.nyx.nyxchat.domain.user.usecase.GetUserProfileUseCase.Result.Success",
            ),
            LayerSources.scan(source, FORBIDDEN).map { it.line to it.name },
        )
    }

    private companion object {
        const val LAYER = "data"

        /** Known leaks, as "data/<path> -> <qualified name>". Keep it empty; see the class KDoc. */
        val ALLOWED: Set<String> = emptySet()

        /** 81 today: far enough below that routine deletions pass, close enough to catch a wrong root. */
        const val MIN_DATA_SOURCES = 60

        /**
         * A `usecase` package anywhere under `com.nyx.nyxchat.domain`, followed by at least one more
         * segment, so `domain.UseCase` (the base interfaces) and a `domain.usecases` package stay clear.
         */
        val FORBIDDEN = Regex("""\bcom\.nyx\.nyxchat\.domain(?:\.[A-Za-z_][A-Za-z0-9_]*)*?\.usecase(?:\.(?:[A-Za-z_][A-Za-z0-9_]*|\*))+""")
    }
}
