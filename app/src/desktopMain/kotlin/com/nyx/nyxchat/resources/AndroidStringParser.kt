package com.nyx.nyxchat.resources

import org.w3c.dom.Element
import org.w3c.dom.Node

/** Reads the text of a `<string>` or `<item>` element the way aapt2 flattens it: tags dropped, quotes and escapes resolved, whitespace collapsed. */
internal object AndroidStringParser {
    private const val XML_WHITESPACE = " \t\r\n"

    fun text(element: Element): String {
        val raw = StringBuilder()
        collect(element, raw)
        return unescape(raw.toString())
    }

    private fun collect(node: Node, out: StringBuilder) {
        var child = node.firstChild
        while (child != null) {
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> out.append(child.nodeValue)
                Node.ELEMENT_NODE -> collect(child, out)
            }
            child = child.nextSibling
        }
    }

    private fun unescape(raw: String): String {
        val out = StringBuilder()
        var quoted = false
        var pendingSpace = false
        var i = 0
        fun emit(c: Char) {
            if (pendingSpace && out.isNotEmpty()) out.append(' ')
            pendingSpace = false
            out.append(c)
        }
        while (i < raw.length) {
            val c = raw[i]
            when {
                c == '\\' && i + 1 < raw.length -> {
                    i++
                    when (val next = raw[i]) {
                        'n' -> emit('\n')
                        't' -> emit('\t')
                        'u' -> {
                            val hex = raw.substring(i + 1, minOf(i + 5, raw.length))
                            emit(hex.toInt(16).toChar())
                            i += hex.length
                        }
                        else -> emit(next)
                    }
                }
                c == '"' -> quoted = !quoted
                c in XML_WHITESPACE && !quoted -> pendingSpace = true
                else -> emit(c)
            }
            i++
        }
        return out.toString()
    }
}
