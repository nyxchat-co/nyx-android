package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Ratchet for the build wiring and the boundaries of the call media engine (`docs/protocols/calls.md`, "Media",
 * the calls protocol). It reads the build files and the main sources as text, so it runs on the plain JVM;
 * the Test tasks declare the three build files as inputs, so a cached result cannot hide a change
 * to them.
 *
 * - The WebRTC AAR ships no consumer R8 rules, and libwebrtc's native code finds Java classes,
 *   methods and fields by name through JNI: `proguard-rules.pro` keeps `livekit.org.webrtc` whole, with
 *   the reason on the line above the rule.
 * - The APK carries the two ABIs Navia ships, arm64-v8a and x86_64, and no other: the 32-bit
 *   WebRTC libraries are not 16 KB aligned, and no 32-bit Navia library exists beside them.
 * - The catalog pins `io.github.webrtc-sdk:android` at the reviewed version.
 * - Nothing gives libwebrtc a logger, since any logger makes it write to logcat (`WebRtcRuntime`).
 * - No STUN URL is ever configured, so no `stun:` or `stuns:` appears in the main sources.
 * - `livekit.org.webrtc` is named only under `data/call/webrtc`, the adapter only a device exercises.
 * - `data/call` names nothing under `data.local`, `data.navia`, `data.crypto` or
 *   `data.websocket`: the engine stays key-free and transport-free, so it can load before the PIN.
 */
class CallMediaBuildTest {

    @Test
    fun `should keep org webrtc whole for JNI, with the reason above the rule`() {
        val lines = repoFile("androidApp/proguard-rules.pro").readLines().map { it.trim() }
        val index = lines.indexOfFirst { it.replace(WHITESPACE, " ") == KEEP_RULE }

        assertTrue("proguard-rules.pro has no `$KEEP_RULE`", index >= 0)
        val above = lines.subList(0, index).lastOrNull { it.isNotEmpty() }.orEmpty()
        assertTrue("the line above `$KEEP_RULE` is not its reason comment: `$above`", above.startsWith("#"))
    }

    @Test
    fun `should give libwebrtc no logger, and keep the field that stops LiveKit from giving it one`() {
        val loggers = LayerSources.scanLayer(ALL, WEBRTC_LOGGER)
        val rules = repoFile("androidApp/proguard-rules.pro").readLines().map { it.trim() }

        assertEquals("a libwebrtc logger in the main sources:\n" + loggers.joinToString("\n"), emptyList<SourceReference>(), loggers)
        assertTrue("proguard-rules.pro has no `$LIVEKIT_KEEP_RULE`", LIVEKIT_KEEP_RULE in rules)
    }

    @Test
    fun `should package exactly the two 64-bit ABIs Navia ships`() {
        val script = LayerSources.blankComments(repoFile("androidApp/build.gradle.kts").readText())
        val filters = ABI_FILTERS.findAll(script).toList()

        assertEquals("expected one abiFilters statement, found ${filters.size}", 1, filters.size)
        val abis = QUOTED.findAll(filters.single().groupValues[1]).map { it.groupValues[1] }.toList()
        assertEquals(listOf("arm64-v8a", "x86_64"), abis)
    }

    @Test
    fun `should pin the WebRTC AAR in the catalog and use it only through the catalog`() {
        val catalog = repoFile("gradle/libs.versions.toml").readLines().map { it.substringBefore('#').trim() }
        val script = LayerSources.blankComments(repoFile("app/build.gradle.kts").readText())

        assertTrue("no `webrtc = \"$WEBRTC_VERSION\"` in [versions]", catalog.any { it.replace(WHITESPACE, "") == "webrtc=\"$WEBRTC_VERSION\"" })
        assertTrue(
            "no `webrtc-android` library entry for $WEBRTC_MODULE",
            catalog.any { it.replace(WHITESPACE, "") == "webrtc-android={module=\"$WEBRTC_MODULE\",version.ref=\"webrtc\"}" },
        )
        assertTrue("app/build.gradle.kts does not use libs.webrtc.android", script.contains("implementation(libs.webrtc.android)"))
        assertTrue("app/build.gradle.kts names the WebRTC module as a raw string", !script.contains(WEBRTC_MODULE))
    }

    @Test
    fun `should configure no STUN URL anywhere in the main sources`() {
        val stun = LayerSources.scanMainLayer(ALL, STUN_URL)

        assertEquals("a STUN URL in the main sources:\n" + stun.joinToString("\n"), emptyList<SourceReference>(), stun)
    }

    @Test
    fun `should name org webrtc only in the adapter under data call webrtc`() {
        val references = LayerSources.scanLayer(ALL, WEBRTC)
        val outside = references.filterNot { it.path.startsWith(ADAPTER) }

        assertEquals("livekit.org.webrtc outside $ADAPTER:\n" + outside.joinToString("\n"), emptyList<SourceReference>(), outside)
        assertTrue("found no livekit.org.webrtc reference under $ADAPTER, so the scan reads the wrong tree", references.isNotEmpty())
    }

    @Test
    fun `should keep the media engine free of keys, the database and the socket`() {
        val references = LayerSources.scanLayer(ENGINE, KEYED_PACKAGES).filterNot { reference -> HOST_FILES.any { reference.path.endsWith("/$it") } }

        assertEquals("data/call depends on keys or the socket:\n" + references.joinToString("\n"), emptyList<SourceReference>(), references)
        assertTrue("found no source under data/call", LayerSources.sources(ENGINE).isNotEmpty())
    }

    /**
     * Gradle runs unit tests from the module directory (`app/`); an IDE may run them from the
     * repository root. Walks up to the directory holding `settings.gradle.kts`.
     */
    private fun repoFile(path: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile) {
                return File(dir, path).also { check(it.isFile) { "missing $it" } }
            }
            dir = dir.parentFile
        }
        error("repository root not found from ${File("").absolutePath}")
    }

    private companion object {
        const val WEBRTC_VERSION = "150.7871.10"
        const val WEBRTC_MODULE = "io.github.webrtc-sdk:android-prefixed"
        const val KEEP_RULE = "-keep class livekit.org.webrtc.** { *; }"

        const val LIVEKIT_KEEP_RULE = "-keep class io.livekit.android.dagger.RTCModule { private static boolean hasInitializedWebrtc; }"

        /** The whole main source set; [LayerSources] reports paths relative to it. */
        const val ALL = ""
        const val ENGINE = "data/call"

        /** The call host: the files that run the call on the real app and so do touch keys, Room and the socket. */
        val HOST_FILES = setOf(
            "AndroidCallEnvironment.kt", "AndroidCallSurface.kt", "CallFrameHandler.kt", "CallLogRepositoryImpl.kt", "CallNotifications.kt", "CallPeerResolver.kt",
            "CallRuntime.kt", "CallService.kt", "CallStores.kt", "CallTransport.kt", "RingWakeHandler.kt", "TelecomCallAdapter.kt",
        )
        const val ADAPTER = "data/call/webrtc/"

        val WHITESPACE = Regex("""\s+""")
        val ABI_FILTERS = Regex("""\babiFilters\b[^\n]*?listOf\(([^)]*)\)""")
        val QUOTED = Regex(""""([^"]*)"""")
        val STUN_URL = Regex("""\bstuns?:""", RegexOption.IGNORE_CASE)
        val WEBRTC_LOGGER = Regex("""\b(?:setInjectableLogger|enableLogToDebugOutput|enableWebRTCLogging|CallSessionFileRotatingLogSink)\b""")
        val WEBRTC = Regex("""\blivekit\.org\.webrtc\b""")
        val KEYED_PACKAGES = Regex("""\bcom\.nyx\.nyxchat\.data\.(?:local|navia|crypto|websocket)\b""")
    }
}
