package com.nyx.nyxchat.architecture

import kotlinx.coroutines.flow.Flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A DAO Flow told of a change after the lock re-queries into the key gate's refusal and ends with
 * it, in whatever scope collects it. Each one is therefore exposed through `endOnLock()` where it
 * first leaves the DAO. This finds every DAO method that returns a [Flow] by reflection, then
 * every call of it on a `…Dao` receiver in the main sources, and requires `endOnLock()` in the same statement. A DAO
 * Flow added without the operator fails here.
 */
class DaoFlowEndOnLockTest {

    @Test
    fun `every DAO Flow is exposed through endOnLock`() {
        val flowMethods = daoFlowMethodNames()
        assertTrue("found no DAO Flow methods; the scan is broken", flowMethods.isNotEmpty())

        val sourceFiles = LayerSources.sources("")
        val unguarded = sourceFiles.flatMap { file ->
            if (file.path.contains("/data/local/database/dao/")) return@flatMap emptyList()
            val text = LayerSources.blankComments(file.readText())
            flowMethods.flatMap { name ->
                Regex("""(?i:dao)(?:\.get\(\))?\s*\.$name\(""").findAll(text).mapNotNull { match ->
                    val statement = statementAt(text, match.range.first)
                    // A one-shot read is allowed: first()/firstOrNull() ends the Flow after the first value
                    val oneShot = Regex("""\)\s*\.(first|firstOrNull|single)\(""").containsMatchIn(statement)
                    if ("endOnLock()" in statement || oneShot) null else "${file.name}: Dao.$name(...)"
                }.toList()
            }
        }

        assertEquals("DAO Flows exposed without endOnLock()", emptyList<String>(), unguarded)
    }

    /** The function body around [index]: from the last `fun ` before it to the next `fun ` after it. */
    private fun statementAt(text: String, index: Int): String {
        val start = text.lastIndexOf("fun ", index).let { if (it < 0) 0 else it }
        val end = text.indexOf("fun ", index).let { if (it < 0) text.length else it }
        return text.substring(start, end)
    }

    private fun daoFlowMethodNames(): Set<String> = LayerSources.sources("data/local/database/dao")
        .filter { it.extension == "kt" }
        .map { Class.forName("com.nyx.nyxchat.data.local.database.dao.${it.nameWithoutExtension}") }
        .filter { it.isInterface || java.lang.reflect.Modifier.isAbstract(it.modifiers) }
        .flatMap { it.declaredMethods.toList() }
        .filter { Flow::class.java.isAssignableFrom(it.returnType) }
        .map { it.name }
        .toSet()
}
