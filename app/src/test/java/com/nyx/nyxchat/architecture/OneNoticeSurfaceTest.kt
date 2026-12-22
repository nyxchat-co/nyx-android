package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ratchet for the app's one feedback surface: the glass banner of `InAppNotifier`. A copy, a
 * save or a failed action is told through it, so no screen floats a system toast or a snackbar of
 * its own, in a different place and style from the others.
 */
class OneNoticeSurfaceTest {

    @Test
    fun `no toast or snackbar is built anywhere in the app`() {
        val found = LayerSources.scanLayer("", FORBIDDEN)

        assertEquals(
            "feedback outside the in-app notifier; use InAppNotifier:\n" + found.joinToString("\n"),
            emptyList<SourceReference>(),
            found,
        )
    }

    @Test
    fun `the scan sees what it forbids`() {
        val source = """
            package com.nyx.nyxchat.ui.sample

            // Toast.makeText in a comment
            fun Sample() {
                Toast.makeText(context, "x", Toast.LENGTH_SHORT).show()
                SnackbarHost(hostState)
                val state = SnackbarHostState()
                snackbarHostState.showSnackbar("x")
            }
        """.trimIndent()

        assertEquals(listOf("Toast.makeText", "SnackbarHost", "SnackbarHostState", "showSnackbar"), LayerSources.scan(source, FORBIDDEN).map { it.name })
    }

    private companion object {
        val FORBIDDEN = Regex("""Toast\.makeText|\bSnackbar\w*|\bshowSnackbar\b""")
    }
}
