package com.nyx.nyxchat.util

import android.util.Log
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock

/**
 * Records every [android.util.Log] call made on the creating thread, for JVM tests that run
 * without Robolectric (and so without `ShadowLog`). Close it when done; `use` does that.
 *
 * Mockito's static mock is thread-local, so only code running on the test's own thread is seen:
 * a `runTest` body, and coroutines on a test dispatcher that runs there.
 */
internal class LogCapture : AutoCloseable {
    /** One log call: its [level] (`Log.WARN`, `Log.ERROR`, ...), [tag], [msg] and [throwable]. */
    data class Line(val level: Int, val tag: String, val msg: String, val throwable: Throwable?)

    private val recorded = mutableListOf<Line>()

    private val log: MockedStatic<Log> = Mockito.mockStatic(Log::class.java) { invocation -> record(invocation) }

    /** The lines logged at [level] under [tag], in order. */
    fun lines(tag: String, level: Int): List<Line> = recorded.filter { it.tag == tag && it.level == level }

    override fun close() = log.close()

    private fun record(invocation: InvocationOnMock): Any? {
        val level = LEVELS[invocation.method.name]
        val args = invocation.arguments
        if (level != null && args.size >= 2 && args[0] is String) {
            recorded += Line(
                level = level,
                tag = args[0] as String,
                msg = args[1] as? String ?: "",
                throwable = args.filterIsInstance<Throwable>().firstOrNull(),
            )
        }
        return when (invocation.method.returnType) {
            Int::class.javaPrimitiveType -> 0
            Boolean::class.javaPrimitiveType -> false
            String::class.java -> ""
            else -> null
        }
    }

    private companion object {
        val LEVELS = mapOf(
            "v" to Log.VERBOSE,
            "d" to Log.DEBUG,
            "i" to Log.INFO,
            "w" to Log.WARN,
            "e" to Log.ERROR,
        )
    }
}
