package com.nyx.nyxchat.resources

import org.w3c.dom.Element
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.DocumentBuilderFactory

/** The Android resource tree of the library as it travels in the desktop jar: ids from R, text from the values files, drawables and fonts as streams. */
object AndroidResources {
    private val names = ConcurrentHashMap<String, List<String>>()
    private val texts = ConcurrentHashMap<String, Texts>()

    private class Texts(val strings: Map<String, String>, val plurals: Map<String, Map<String, String>>)

    fun string(id: Int, locale: Locale): String = textsFor(locale).strings.getValue(nameOf("string", id))

    fun entryName(type: String, id: Int): String = nameOf(type, id)

    fun plural(id: Int, quantity: Int, locale: Locale): String {
        val items = textsFor(locale).plurals.getValue(nameOf("plurals", id))
        return items[PluralRules.category(locale.language, quantity)] ?: items.getValue("other")
    }

    fun open(type: String, id: Int): InputStream {
        val name = nameOf(type, id)
        val loader = AndroidResources::class.java.classLoader
        return DIRECTORIES.getValue(type).firstNotNullOfOrNull { dir ->
            EXTENSIONS.firstNotNullOfOrNull { loader.getResourceAsStream("res/$dir/$name.$it") }
        } ?: error("No $type resource $name")
    }

    private fun nameOf(type: String, id: Int): String {
        require(id ushr 24 == 0x7f) { "Not a resource id: $id" }
        return names.getOrPut(type) { lines("res/ids/$type.txt") }[id and 0xFFFF]
    }

    private fun textsFor(locale: Locale): Texts {
        val values = valueDirectories(locale)
        return texts.getOrPut(values.joinToString()) {
            val strings = HashMap<String, String>()
            val plurals = HashMap<String, Map<String, String>>()
            for (dir in values.asReversed()) {
                for (file in lines("res/ids/value-files.txt").filter { it.startsWith("$dir/") }) {
                    val root = parse(file)
                    var node = root.firstChild
                    while (node != null) {
                        if (node is Element) {
                            when (node.tagName) {
                                "string" -> strings[node.getAttribute("name")] = AndroidStringParser.text(node)
                                "plurals" -> plurals[node.getAttribute("name")] = quantities(node)
                            }
                        }
                        node = node.nextSibling
                    }
                }
            }
            Texts(strings, plurals)
        }
    }

    private fun quantities(plurals: Element): Map<String, String> {
        val items = plurals.getElementsByTagName("item")
        return (0 until items.length).map { items.item(it) as Element }.associate { it.getAttribute("quantity") to AndroidStringParser.text(it) }
    }

    private fun valueDirectories(locale: Locale): List<String> {
        val specific = "values-${locale.language}"
        return if (lines("res/ids/value-files.txt").any { it.startsWith("$specific/") }) listOf(specific, "values") else listOf("values")
    }

    private fun parse(path: String): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isNamespaceAware = false
        }
        val stream = checkNotNull(AndroidResources::class.java.classLoader.getResourceAsStream("res/$path")) { "Missing res/$path" }
        return stream.use { factory.newDocumentBuilder().parse(it).documentElement }
    }

    private fun lines(path: String): List<String> = checkNotNull(AndroidResources::class.java.classLoader.getResourceAsStream(path)) { "Missing $path" }
        .use { it.bufferedReader().readLines() }
        .filter { it.isNotEmpty() }

    private val DIRECTORIES = mapOf(
        "drawable" to listOf("drawable", "drawable-nodpi"),
        "font" to listOf("font"),
        "raw" to listOf("raw"),
    )
    private val EXTENSIONS = listOf("xml", "png", "webp", "ttf", "txt")
}
