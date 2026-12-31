package com.nyx.nyxchat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every library `app/build.gradle.kts` ships directly has a row in `THIRD_PARTY_NOTICES.md`, and the rows of the play-only
 * libraries are in the part the foss APK's copy leaves out.
 */
class ThirdPartyNoticesTest {
    private val notices = File("../THIRD_PARTY_NOTICES.md").readText()

    @Test
    fun `every direct dependency has a row in the notices`() {
        val listed = modulesOf(notices)

        val missing = directModules().filterNot { it in listed }

        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun `the direct play dependencies are in the play-only part and no other direct dependency is`() {
        val playOnly = modulesOf(notices.substringAfter(PLAY_ONLY_HEADING).substringBefore("\n## "))
        val play = directModules { it.startsWith("\"playImplementation\"(") }

        assertEquals(emptyList<String>(), play.filterNot { it in playOnly })
        assertEquals(emptyList<String>(), (directModules() - play.toSet()).filter { it in playOnly })
    }

    @Test
    fun `every Android library under MIT or BSD has its copyright line`() {
        val android = notices.substringAfter("## Android libraries (Gradle)").substringBefore("\n## ")

        val owing = modulesOf(android.lines().filter { ASKS_FOR_A_HOLDER.containsMatchIn(it) }.joinToString("\n"))

        assertTrue("no MIT or BSD library found", owing.isNotEmpty())
        assertEquals(emptyList<String>(), owing.filterNot { "\n- $it: Copyright" in android })
    }

    private fun modulesOf(text: String) = text.lines()
        .filter { it.startsWith("| ") }
        .map { it.removePrefix("| ").substringBefore(" |") }
        .toSet()

    private fun directModules(select: (String) -> Boolean = { true }): List<String> {
        val catalog = File("../gradle/libs.versions.toml").readLines()
            .dropWhile { it.trim() != "[libraries]" }
            .drop(1)
            .takeWhile { !it.startsWith("[") }
            .mapNotNull { CATALOG_ENTRY.matchEntire(it.trim()) }
            .associate { entry ->
                val body = entry.groupValues[2]
                val module = Regex("""module\s*=\s*"([^"]+)"""").find(body)?.groupValues?.get(1)
                    ?: Regex("""group\s*=\s*"([^"]+)",\s*name\s*=\s*"([^"]+)"""").find(body)!!
                        .destructured.let { (group, name) -> "$group:$name" }
                entry.groupValues[1] to module
            }

        return File("build.gradle.kts").readLines()
            .map { it.trim() }
            .filter { DIRECT.containsMatchIn(it) && "platform(" !in it && select(it) }
            .mapNotNull { line ->
                Regex("""\(libs\.([\w.]+)""").find(line)?.let { catalog.getValue(it.groupValues[1].replace('.', '-')) }
                    ?: Regex("""\("([^":]+:[^":]+)""").find(line)?.groupValues?.get(1)
            }
            .distinct()
    }

    private companion object {
        const val PLAY_ONLY_HEADING = "### Play build only"
        val ASKS_FOR_A_HOLDER = Regex("""\| (MIT|BSD-[23]-Clause) \|$""")
        val CATALOG_ENTRY = Regex("""([\w-]+)\s*=\s*\{(.*)\}""")
        val DIRECT = Regex("""^(implementation|api|"playImplementation")\(""")
    }
}
