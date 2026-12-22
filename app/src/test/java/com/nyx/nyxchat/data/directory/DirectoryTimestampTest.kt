package com.nyx.nyxchat.data.directory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The timestamp vectors shared with `navia-server`'s `parse_timestamp`
 * (`only_the_one_spelling_of_a_timestamp_parses`): one spelling of one instant passes, and
 * everything the signed bytes could spell differently is refused.
 */
class DirectoryTimestampTest {

    @Test
    fun `should parse the one spelling of a timestamp`() {
        assertEquals(1_787_473_800_000L, parseDirectoryTimestamp("2026-08-23T08:30:00Z"))
    }

    @Test
    fun `should refuse every other spelling and every impossible time`() {
        val refused = listOf(
            "",
            "2026-08-23T08:30:00.000Z",
            "2026-08-23T08:30:00+00:00",
            "2026-08-23T08:30:00z",
            "2026-08-23t08:30:00Z",
            "2026-08-23 08:30:00Z",
            "2026-8-23T08:30:00Z",
            "+026-08-23T08:30:00Z",
            "\u0662026-08-23T08:30:00Z",
            "2026-02-30T08:30:00Z",
            "2026-08-23T24:00:00Z",
            "2026-08-23T23:59:60Z",
            "2026-08-23T08:30:00Z ",
            // `$` in a Java regex also matches before a final line break
            "2026-08-23T08:30:00Z\n",
        )

        refused.forEach { assertNull(it, parseDirectoryTimestamp(it)) }
    }
}
