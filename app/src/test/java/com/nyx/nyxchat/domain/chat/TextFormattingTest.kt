package com.nyx.nyxchat.domain.chat

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextFormattingTest {

    @Test
    fun `the shared vectors parse to their spans`() {
        val vectors = JsonParser.parseReader(
            javaClass.classLoader!!.getResourceAsStream("text_formatting_vectors.json")!!.reader(),
        ).asJsonArray

        vectors.forEach { element ->
            val vector = element.asJsonObject
            val name = vector["name"].asString
            fun ranges(key: String) = vector[key]?.asJsonArray?.map { it.asJsonArray[0].asInt until it.asJsonArray[1].asInt }.orEmpty()

            val formatted = TextFormatting.parse(vector["input"].asString, ranges("links"), ranges("opaque"))

            assertEquals(name, vector["text"].asString, formatted.text)
            val expected = vector["spans"].asJsonArray.map {
                val span = it.asJsonObject
                TextFormatting.Span(
                    TextFormatting.Style.valueOf(span["style"].asString.replaceFirstChar(Char::uppercase)),
                    span["start"].asInt,
                    span["end"].asInt,
                )
            }
            assertEquals(name, expected, formatted.spans)
        }
    }

    @Test
    fun `a link inside bold keeps its place in the shown text`() {
        val raw = "*see https://a.example/x*"
        val formatted = TextFormatting.parse(raw, listOf(5..23))

        val start = formatted.shown(5)
        val end = formatted.shown(24)

        assertEquals("https://a.example/x", formatted.text.substring(start, end))
    }

    @Test
    fun `a search match maps onto the shown text`() {
        val raw = "a *bold word* here"
        val formatted = TextFormatting.parse(raw)
        val match = raw.indexOf("word")

        val start = formatted.shown(match)
        val end = formatted.shown(match + 4)

        assertEquals("word", formatted.text.substring(start, end))
    }

    @Test
    fun `a long run of unclosed openers parses in linear time`() {
        fun fastest(input: String): Long = (1..5).minOf {
            val started = System.nanoTime()
            TextFormatting.parse(input)
            System.nanoTime() - started
        }

        listOf("*a ", "```a ").forEach { unit ->
            fastest(unit.repeat(2_000))
            val small = fastest(unit.repeat(5_000))
            val large = fastest(unit.repeat(40_000))

            // 8x the input: about 8x the time when linear, about 64x when quadratic.
            assertTrue("$unit: ${small}ns -> ${large}ns", large < small * 24)
        }
    }
}
