package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ratchet for the Application's field injection (`docs/protocols/push.md` row 16,
 * `docs/protocols/attachments.md`). Hilt injects the fields inside `super.onCreate()`, before SQLCipher's
 * native library is loaded, in every process the app starts, isolated ones included. Each field is
 * a `dagger.Lazy` or a `Provider`, so injection builds nothing, and `onCreate` resolves each one
 * where it uses it.
 *
 * The order of `onCreate` is pinned too: the isolated decoder's process returns before the library
 * loads (`IsolatedProcessStartTest` runs it), the library loads before any field is resolved, and
 * the app lock starts before the liveness monitor, since both observe the process lifecycle and
 * the lock has to decide first whether a foregrounding locks the session.
 */
class ApplicationInjectionTest {

    private val source by lazy { LayerSources.blankComments(LayerSources.file(APPLICATION).readText()) }

    @Test
    fun `every injected field of the Application is a Lazy or a Provider`() {
        val fields = INJECT_FIELD.findAll(source).map { it.groupValues[1] to it.groupValues[2].trim() }.toList()

        assertTrue("found only ${fields.size} injected fields in $APPLICATION", fields.size >= MIN_FIELDS)
        val eager = fields.filterNot { (_, type) -> DEFERRED.matches(type) }
        assertEquals("fields built at injection:\n" + eager.joinToString("\n"), emptyList<Pair<String, String>>(), eager)
    }

    @Test
    fun `SQLCipher's library loads before any injected field is resolved`() {
        val load = source.indexOf(LOAD_SQLCIPHER)
        val firstResolve = RESOLVE.find(source)?.range?.first

        assertTrue("$LOAD_SQLCIPHER is gone from $APPLICATION", load >= 0)
        assertTrue("no field is resolved in $APPLICATION", firstResolve != null)
        assertTrue("a field is resolved before $LOAD_SQLCIPHER", load < firstResolve!!)
    }

    @Test
    fun `the isolated decoder's process returns before SQLCipher's library loads`() {
        val isolatedReturn = source.indexOf(ISOLATED_RETURN)
        val load = source.indexOf(LOAD_SQLCIPHER)

        assertTrue("$ISOLATED_RETURN is gone from $APPLICATION", isolatedReturn >= 0)
        assertTrue("SQLCipher's library loads before the isolated process returns", isolatedReturn < load)
    }

    @Test
    fun `WorkManager's configuration resolves the Hilt worker factory and nothing else, after onCreate`() {
        val start = source.indexOf(WORK_MANAGER_CONFIGURATION)
        assertTrue("$APPLICATION is not WorkManager's Configuration.Provider", source.contains("Configuration.Provider") && start >= 0)
        val getter = source.substring(start).let { rest -> rest.substring(0, NEXT_MEMBER.find(rest, 1)?.range?.first ?: rest.length) }

        assertEquals(listOf("workerFactory.get()"), RESOLVE.findAll(getter).map { it.value }.toList())
        assertTrue("the configuration is read before $LOAD_SQLCIPHER", source.indexOf(LOAD_SQLCIPHER) < start)
    }

    @Test
    fun `the app lock starts before the liveness monitor`() {
        val appLock = source.indexOf("appLockObserver.get().start()")
        val liveness = source.indexOf("webSocketLivenessMonitor.get().start()")

        assertTrue("the app lock is not started in $APPLICATION", appLock >= 0)
        assertTrue("the liveness monitor is not started in $APPLICATION", liveness >= 0)
        assertTrue("the liveness monitor starts before the app lock", appLock < liveness)
    }

    @Test
    fun `the application module's subclass adds no injection or onCreate of its own`() {
        val subclass = LayerSources.blankComments(LayerSources.file("NyxChat.kt").readText())

        assertTrue("NyxChat is not a bare NyxApplicationBase subclass", subclass.contains("class NyxChat : NyxApplicationBase()"))
        assertTrue("NyxChat declares members", !subclass.contains("{") && !subclass.contains("@Inject"))
    }

    private companion object {
        const val APPLICATION = "NyxApplicationBase.kt"

        /** Through the `loadLibrary` seam, which is `System.loadLibrary` outside tests. */
        const val LOAD_SQLCIPHER = "loadLibrary(\"sqlcipher\")"
        const val ISOLATED_RETURN = "if (isIsolatedProcess()) return"

        /** Eight today. */
        const val MIN_FIELDS = 8

        const val WORK_MANAGER_CONFIGURATION = "override val workManagerConfiguration"

        /** The start of the member after the configuration getter. */
        val NEXT_MEMBER = Regex("""\n    (?:override |private |internal |public )*(?:fun|val|var) """)

        val INJECT_FIELD = Regex("""@Inject\s+(?:lateinit\s+)?var\s+(\w+)\s*:\s*([^\n=]+)""")
        val DEFERRED = Regex("""(?:dagger\.)?Lazy<.+>|(?:javax\.inject\.)?Provider<.+>""")
        val RESOLVE = Regex("""\b\w+\.get\(\)""")
    }
}
