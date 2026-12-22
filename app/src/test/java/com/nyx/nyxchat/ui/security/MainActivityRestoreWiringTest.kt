package com.nyx.nyxchat.ui.security

import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `MainActivity` starts every new process on the PIN the way [RestoreProbeActivity] does in
 * [ProcessDeathRestoreTest]. Robolectric cannot build `MainActivity` (it needs the whole Hilt
 * graph), so the probe stands in for it there, and this ratchet keeps the two in step. It reads
 * `ui/MainActivity.kt` with its comments blanked, and fails when an edit drops one of the calls the
 * probe makes:
 *
 * - `onCreate` cleans its intent, `intent = LaunchIntents.sanitized(this, intent)` or the same with
 *   `setIntent`, before it calls `super.onCreate`;
 * - when `onCreate` hands that intent to `NotificationRouteHandler.handleStartingIntent`, the
 *   cleaning keeps a notification tap's routing extras, `NotificationIntents.EXTRA_ROUTE` and
 *   `NotificationIntents.EXTRA_TOKEN`. A plain launch carries none, so the tab the tap asks for
 *   (`docs/protocols/push.md`) would never be shown;
 * - `super.onCreate` is handed `ProcessInstanceState.current.restorable(savedInstanceState)`, never
 *   the saved state as it came;
 * - `onSaveInstanceState` calls `super.onSaveInstanceState(outState)` and stamps `outState` with
 *   `ProcessInstanceState.current.stamp(outState)`. Without the stamp, a rotation would drop the
 *   screen.
 */
class MainActivityRestoreWiringTest {

    @Test
    fun `should clean the intent, restore only this process's state and stamp what MainActivity saves`() {
        val source = LayerSources.file("ui/MainActivity.kt").readText()

        assertEquals(emptyList<String>(), wiringProblems(source))
    }

    @Test
    fun `should report nothing for an activity wired as the probe is`() {
        assertEquals(emptyList<String>(), wiringProblems(WIRED))
    }

    @Test
    fun `should report the saved state handed to super onCreate as it came`() {
        // Given
        val source = WIRED.replace("ProcessInstanceState.current.restorable(savedInstanceState)", "savedInstanceState")

        // When / Then
        assertEquals(listOf("super.onCreate(savedInstanceState) restores state an earlier process saved"), wiringProblems(source))
    }

    @Test
    fun `should report a saved state that is not stamped`() {
        // Given
        val source = WIRED.replace("        ProcessInstanceState.current.stamp(outState)\n", "")

        // When / Then
        assertEquals(listOf("onSaveInstanceState does not call ProcessInstanceState.current.stamp(outState)"), wiringProblems(source))
    }

    @Test
    fun `should report an intent cleaned after super onCreate`() {
        // Given
        val cleaning = "        intent = LaunchIntents.sanitized(this, intent)\n"
        val source = WIRED.replace(cleaning, "").replace(SET_CONTENT, cleaning + SET_CONTENT)

        // When / Then
        assertEquals(listOf("onCreate cleans its intent only after super.onCreate"), wiringProblems(source))
    }

    @Test
    fun `should report a starting intent routed after a cleaning that drops the routing extras`() {
        // Given - a notification tap's tab asked for with the intent cleaned of every extra
        val source = WIRED.replace(SET_CONTENT, ROUTES_STARTING_INTENT_CALL + SET_CONTENT)

        // When / Then
        assertEquals(
            listOf(
                "onCreate routes its starting intent, but LaunchIntents.sanitized drops NotificationIntents.EXTRA_ROUTE",
                "onCreate routes its starting intent, but LaunchIntents.sanitized drops NotificationIntents.EXTRA_TOKEN",
            ),
            wiringProblems(source),
        )
    }

    @Test
    fun `should report nothing for a routed starting intent whose routing extras are kept`() {
        // Given
        val source = WIRED
            .replace("LaunchIntents.sanitized(this, intent)", KEEPS_ROUTING_EXTRAS)
            .replace(SET_CONTENT, ROUTES_STARTING_INTENT_CALL + SET_CONTENT)

        // When / Then
        assertEquals(emptyList<String>(), wiringProblems(source))
    }

    @Test
    fun `should not count the calls written in comments`() {
        // Given - every call the ratchet looks for, in comments only
        val source = """
            class MainActivity : AppCompatActivity() {
                override fun onCreate(savedInstanceState: Bundle?) {
                    // intent = LaunchIntents.sanitized(this, intent)
                    /* super.onCreate(ProcessInstanceState.current.restorable(savedInstanceState)) */
                    super.onCreate(savedInstanceState)
                }

                override fun onSaveInstanceState(outState: Bundle) {
                    super.onSaveInstanceState(outState)
                    /** [ProcessInstanceState.current.stamp(outState)] */
                }
            }
        """.trimIndent()

        // When
        val problems = wiringProblems(source)

        // Then
        assertTrue(problems.toString(), "onCreate does not clean its intent with LaunchIntents.sanitized" in problems)
        assertTrue(problems.toString(), "super.onCreate(savedInstanceState) restores state an earlier process saved" in problems)
        assertTrue(problems.toString(), "onSaveInstanceState does not call ProcessInstanceState.current.stamp(outState)" in problems)
    }

    /** What is missing from [source]'s wiring, one line per problem; empty when it is wired as the probe is. */
    private fun wiringProblems(source: String): List<String> {
        val code = LayerSources.blankComments(source)
        val problems = mutableListOf<String>()

        val onCreate = functionBody(code, ON_CREATE) ?: return listOf("no onCreate(savedInstanceState: Bundle?) override")
        val superCalls = SUPER_ON_CREATE.findAll(onCreate).toList()
        if (superCalls.isEmpty()) problems += "onCreate does not call super.onCreate"
        superCalls
            .filter { it.groupValues[1].withoutWhitespace() != RESTORABLE }
            .forEach { problems += "super.onCreate(${it.groupValues[1].trim()}) restores state an earlier process saved" }

        val cleaning = CLEANS_INTENT.find(onCreate)
        when {
            cleaning == null -> problems += "onCreate does not clean its intent with LaunchIntents.sanitized"
            superCalls.any { it.range.first < cleaning.range.first } -> problems += "onCreate cleans its intent only after super.onCreate"
        }

        if (cleaning != null && ROUTES_STARTING_INTENT.containsMatchIn(onCreate)) {
            val kept = SANITIZED.find(onCreate, cleaning.range.first)?.groupValues?.get(1).orEmpty().split(NOT_A_NAME).toSet()
            ROUTING_EXTRAS
                .filterNot { it in kept }
                .forEach { problems += "onCreate routes its starting intent, but LaunchIntents.sanitized drops $it" }
        }

        val onSave = functionBody(code, ON_SAVE_INSTANCE_STATE)
        when {
            onSave == null -> problems += "no onSaveInstanceState(outState: Bundle) override"
            !SUPER_ON_SAVE.containsMatchIn(onSave) -> problems += "onSaveInstanceState does not call super.onSaveInstanceState(outState)"
            !STAMP.containsMatchIn(onSave) -> problems += "onSaveInstanceState does not call ProcessInstanceState.current.stamp(outState)"
        }
        return problems
    }

    /** The body of the function [signature] opens, from its brace to the matching one, or null. */
    private fun functionBody(code: String, signature: Regex): String? {
        val start = signature.find(code)?.let { code.indexOf('{', it.range.last) }?.takeIf { it >= 0 } ?: return null
        var depth = 0
        for (i in start until code.length) {
            when (code[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return code.substring(start, i + 1)
            }
        }
        return null
    }

    private fun String.withoutWhitespace() = filterNot(Char::isWhitespace)

    private companion object {
        val ON_CREATE = Regex("""override\s+fun\s+onCreate\(\s*savedInstanceState\s*:\s*Bundle\?\s*\)""")
        val ON_SAVE_INSTANCE_STATE = Regex("""override\s+fun\s+onSaveInstanceState\(\s*outState\s*:\s*Bundle\s*\)""")

        /** A `super.onCreate(...)` call, its argument (two levels of parentheses deep at most) in group 1. */
        val SUPER_ON_CREATE = Regex("""super\.onCreate\(((?:[^()]|\((?:[^()]|\([^()]*\))*\))*)\)""")
        const val RESTORABLE = "ProcessInstanceState.current.restorable(savedInstanceState)"

        val CLEANS_INTENT = Regex("""(?:\bintent\s*=|\bsetIntent\()\s*LaunchIntents\.sanitized\(\s*this\s*,\s*intent\b""")

        /** A `LaunchIntents.sanitized(...)` call, its arguments (two levels of parentheses deep at most) in group 1. */
        val SANITIZED = Regex("""LaunchIntents\.sanitized\(((?:[^()]|\((?:[^()]|\([^()]*\))*\))*)\)""")
        val NOT_A_NAME = Regex("""[^\w.]+""")

        /** A notification tap's routing extras, which `NotificationIntents.routeOf` reads off the cleaned intent. */
        val ROUTING_EXTRAS = listOf("NotificationIntents.EXTRA_ROUTE", "NotificationIntents.EXTRA_TOKEN")
        val ROUTES_STARTING_INTENT = Regex("""\bhandleStartingIntent\(""")
        val SUPER_ON_SAVE = Regex("""super\.onSaveInstanceState\(\s*outState\s*\)""")
        val STAMP = Regex("""ProcessInstanceState\.current\.stamp\(\s*outState\s*\)""")

        const val SET_CONTENT = "        setContent { }\n"
        const val ROUTES_STARTING_INTENT_CALL = "        if (savedInstanceState == null) notificationRouteHandler.handleStartingIntent(intent)\n"
        const val KEEPS_ROUTING_EXTRAS =
            "LaunchIntents.sanitized(this, intent, keptStringExtras = listOf(NotificationIntents.EXTRA_ROUTE, NotificationIntents.EXTRA_TOKEN))"

        /** An activity wired as [RestoreProbeActivity] is, with `MainActivity`'s calls. */
        val WIRED = """
            class MainActivity : AppCompatActivity() {
                override fun onCreate(savedInstanceState: Bundle?) {
                    val splashScreen = installSplashScreen()

                    intent = LaunchIntents.sanitized(this, intent)

                    super.onCreate(ProcessInstanceState.current.restorable(savedInstanceState))

                    lifecycleScope.launch { delay(3000) }
                    setContent { }
                }

                override fun onSaveInstanceState(outState: Bundle) {
                    super.onSaveInstanceState(outState)
                    ProcessInstanceState.current.stamp(outState)
                }
            }
        """.trimIndent() + "\n"
    }
}
