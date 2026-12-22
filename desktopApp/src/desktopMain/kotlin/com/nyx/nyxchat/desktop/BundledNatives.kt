package com.nyx.nyxchat.desktop

import java.io.File

/**
 * Fails when a packaged app would unpack a native library into `java.io.tmpdir`: sqlite-jdbc and JNA only skip the unpacking
 * when the properties set in the launcher point at files that exist.
 */
internal fun verifyBundledNatives(property: (String) -> String?) {
    val sqlite = File(requireNotNull(property("org.sqlite.lib.path")) { "org.sqlite.lib.path is not set" }, requireNotNull(property("org.sqlite.lib.name")) { "org.sqlite.lib.name is not set" })
    check(sqlite.isFile) { "The bundled sqlite library is missing: $sqlite" }
    val jna = File(requireNotNull(property("jna.boot.library.path")) { "jna.boot.library.path is not set" })
    check(jna.listFiles().orEmpty().any { "jnidispatch" in it.name }) { "The bundled JNA library is missing in $jna" }
    check(property("jna.nosys") == "true") { "jna.nosys is not set, JNA could load a library from the system" }
}

internal fun verifyBundledNavia(property: (String) -> String?) {
    val pins = ClassLoader.getSystemResourceAsStream("navia/${systemName(requireNotNull(property("os.name")), requireNotNull(property("os.arch")))}.sha256")
    verifyNaviaNatives(File(requireNotNull(property("jna.library.path")) { "jna.library.path is not set" }), requireNotNull(pins) { "The navia pins are not in the app" }.use { it.readBytes().decodeToString() })
}

internal fun systemName(osName: String, osArch: String): String {
    val os = if (osName.startsWith("Mac")) "macos" else if (osName.startsWith("Windows")) "windows" else "linux"
    return os + "-" + if (osArch == "aarch64" || osArch == "arm64") "arm64" else "x64"
}

/** Fails unless every navia library and nyx-pt in [directory] has the content hash the build pinned for this system. */
internal fun verifyNaviaNatives(directory: File, pins: String) {
    val entries = parsePins(pins)
    check(entries.isNotEmpty()) { "The navia pins are empty" }
    for ((hash, name) in entries) {
        val file = File(directory, name)
        check(file.isFile) { "The bundled navia file $name is missing in $directory" }
        check(contentSha256(file) == hash) { "The bundled navia file $name is not the pinned one" }
    }
}

/** The `<sha256>  <name>` lines of [pins], without blank lines and comments. */
internal fun parsePins(pins: String): List<Pair<String, String>> =
    pins.lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { line -> line.trim().split(Regex("\\s+"), 2).let { it[0] to it[1] } }
