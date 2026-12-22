package com.nyx.nyxchat.architecture

import java.io.File

/**
 * Reads the main source set as text for the layer ratchets ([DomainLayerImportsTest],
 * [UiLayerImportsTest], [DataLayerImportsTest]), so they run on the plain JVM with no compiled
 * classes.
 *
 * A reference is a match of a ratchet's pattern outside comments, in one of two places:
 * - an `import` directive (aliased or wildcard included);
 * - anywhere else in the code: a parameter type, an annotation, a call.
 *
 * Comments are blanked first, nested block comments included, so a KDoc link such as
 * `[com.nyx.nyxchat.ui.security.AppLockObserver]` stays allowed. String literals are kept and do
 * count as references: a `"com.nyx.nyxchat.ui.Foo"` in a log line or a `Class.forName` call is
 * reported, because depending on a class by its name is still depending on it.
 */
internal object LayerSources {
    /** The flavour whose sources the run reads, from the `nyx.flavor` property of the unit test task; play when it is not set (an IDE). */
    val flavor: String = System.getProperty("nyx.flavor") ?: "play"

    /** The `com.nyx.nyxchat` package directories of the source trees that hold the app, relative to the repository root: Android only (the library, with the sources of the flavour under test, and the application module), shared with desktop, and desktop only, and the tests shared by both targets. */
    private val PACKAGE_PATHS = listOf(
        "app/src/main/java/com/nyx/nyxchat",
        "app/src/$flavor/java/com/nyx/nyxchat",
        "androidApp/src/main/java/com/nyx/nyxchat",
        "app/src/jvmShared/kotlin/com/nyx/nyxchat",
        "app/src/desktopMain/kotlin/com/nyx/nyxchat",
        "app/src/jvmSharedTest/kotlin/com/nyx/nyxchat",
        "desktopApp/src/desktopMain/kotlin/com/nyx/nyxchat",
    )

    private const val TRIPLE_QUOTE = "\"\"\""

    private const val TEMPLATE_OPEN = "\${"

    /**
     * Every match of [pattern] in the sources under [layer] (`domain`, `ui`, `data`), with
     * [SourceReference.path] relative to the package root, such as `ui/AppContent.kt`.
     */
    fun scanLayer(layer: String, pattern: Regex): List<SourceReference> = scanFiles(sources(layer), pattern)

    /** [scanLayer] over the source roots that ship in the app, leaving out the test sources shared by both targets. */
    fun scanMainLayer(layer: String, pattern: Regex): List<SourceReference> = scanFiles(sources(layer).filterNot { "/src/jvmSharedTest/" in it.invariantSeparatorsPath }, pattern)

    private fun scanFiles(files: List<File>, pattern: Regex): List<SourceReference> = files.flatMap { file ->
        val path = relativePath(file)
        scan(file.readText(), pattern).map { it.copy(path = path) }
    }

    /** The directories of [layer], one in each source tree that has it. */
    fun layerRoots(layer: String): List<File> = packageRoots().map { File(it, layer) }.filter { it.isDirectory }

    /** The file at [path] under the package root, from whichever source tree holds it. */
    fun file(path: String): File = packageRoots().map { File(it, path) }.firstOrNull { it.isFile } ?: error("no source $path in ${packageRoots()}")

    /** [file] as its path under the package root, such as `ui/AppContent.kt`. */
    fun relativePath(file: File): String {
        val root = packageRoots().first { file.startsWith(it) }
        return file.relativeTo(root).invariantSeparatorsPath
    }

    /** The Kotlin and Java sources under [layer], in a stable order. */
    fun sources(layer: String): List<File> = layerRoots(layer).flatMap { root ->
        root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
    }.sortedBy { relativePath(it) }

    /** Every match of [pattern] outside comments in [source], with its 1-based line. [SourceReference.path] is left blank. */
    fun scan(source: String, pattern: Regex): List<SourceReference> = blankComments(source)
        .lines()
        .flatMapIndexed { index, line ->
            val kind = if (line.trimStart().startsWith("import ")) "import" else "reference"
            pattern.findAll(line).map { SourceReference(path = "", line = index + 1, kind = kind, name = it.value) }.toList()
        }

    /**
     * Gradle runs unit tests from the module directory (`app/`); an IDE may run them from the
     * repository root or below it. Walks up from the working directory to the directory holding
     * `settings.gradle.kts`, so it never picks up another checkout.
     */
    private fun packageRoots(): List<File> {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile && !File(dir, "settings.gradle").isFile) dir = dir.parentFile
        val root = dir ?: error("settings.gradle.kts not found above ${File("").absolutePath}")
        return PACKAGE_PATHS.map { File(root, it) }.filter { it.isDirectory }.ifEmpty { error("no sources under $root; tried $PACKAGE_PATHS") }
    }

    /**
     * Replaces every comment character with a space and keeps newlines, so line numbers survive.
     *
     * A small Kotlin/Java lexer rather than a regex: comment markers inside a string (the `//` of
     * a URL, the block opener in a MIME type such as `image/` plus a star) open no comment, Kotlin
     * block comments nest, and a `${…}` template may hold strings of its own. String and char
     * literals pass through unchanged.
     */
    fun blankComments(source: String): String {
        val out = StringBuilder(source)
        val frames = ArrayDeque<Frame>().apply { addLast(Frame.Code()) }
        var i = 0

        fun blank(until: Int) {
            for (k in i until until) if (out[k] != '\n') out[k] = ' '
            i = until
        }

        while (i < source.length) {
            val c = source[i]
            when (val frame = frames.last()) {
                is Frame.Code -> when {
                    source.startsWith("//", i) -> blank(source.indexOf('\n', i).takeIf { it >= 0 } ?: source.length)
                    source.startsWith("/*", i) -> blank(blockCommentEnd(source, i))
                    source.startsWith(TRIPLE_QUOTE, i) -> {
                        frames.addLast(Frame.RawString)
                        i += TRIPLE_QUOTE.length
                    }
                    c == '"' -> {
                        frames.addLast(Frame.Str)
                        i++
                    }
                    c == '\'' -> i = charLiteralEnd(source, i)
                    c == '{' -> {
                        frame.braces++
                        i++
                    }
                    c == '}' && frame.braces == 0 && frames.size > 1 -> {
                        // Closes a template expression, back into the string that opened it.
                        frames.removeLast()
                        i++
                    }
                    c == '}' -> {
                        frame.braces--
                        i++
                    }
                    else -> i++
                }

                Frame.Str -> when {
                    c == '\\' -> i += 2
                    c == '"' -> {
                        frames.removeLast()
                        i++
                    }
                    source.startsWith(TEMPLATE_OPEN, i) -> {
                        frames.addLast(Frame.Code())
                        i += TEMPLATE_OPEN.length
                    }
                    else -> i++
                }

                Frame.RawString -> when {
                    source.startsWith(TRIPLE_QUOTE, i) -> {
                        // Extra quotes before the closing three belong to the string, so skip them all.
                        i += TRIPLE_QUOTE.length
                        while (i < source.length && source[i] == '"') i++
                        frames.removeLast()
                    }
                    source.startsWith(TEMPLATE_OPEN, i) -> {
                        frames.addLast(Frame.Code())
                        i += TEMPLATE_OPEN.length
                    }
                    else -> i++
                }
            }
        }
        return out.toString()
    }

    /** Index just past the block comment opening at [start], honouring Kotlin's nesting. */
    private fun blockCommentEnd(source: String, start: Int): Int {
        var depth = 0
        var k = start
        while (k < source.length) {
            when {
                source.startsWith("/*", k) -> {
                    depth++
                    k += 2
                }
                source.startsWith("*/", k) -> {
                    depth--
                    k += 2
                    if (depth == 0) return k
                }
                else -> k++
            }
        }
        return source.length
    }

    /** Index just past the char literal opening at [start]: `'x'`, `'\''`, `'\t'`, or a unicode escape. */
    private fun charLiteralEnd(source: String, start: Int): Int {
        var k = start + 1
        if (k < source.length && source[k] == '\\') k++
        k++
        while (k < source.length && source[k] != '\'' && source[k] != '\n') k++
        return minOf(k + 1, source.length)
    }

    /** Where [blankComments] stands: in code (counting braces, to close a `${…}`) or in a string. */
    private sealed interface Frame {
        class Code : Frame {
            var braces = 0
        }

        data object Str : Frame

        data object RawString : Frame
    }
}

/**
 * One forbidden name at one place; [toString] is the line a ratchet prints when it fails.
 *
 * @property path the file, relative to the `com.nyx.nyxchat` package root (`ui/AppContent.kt`).
 * @property kind `import` for an import directive, `reference` for anything else.
 * @property name the qualified name as written, such as `com.nyx.nyxchat.data.security.SecurityManager`.
 */
internal data class SourceReference(val path: String, val line: Int, val kind: String, val name: String) {
    /** Line numbers drift with every edit, so an allowlist entry names only the file and the reference. */
    val allowKey: String get() = "$path -> $name"

    override fun toString() = "$path:$line  $kind $name"
}
