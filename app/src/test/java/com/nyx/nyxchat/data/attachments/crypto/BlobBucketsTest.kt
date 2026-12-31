package com.nyx.nyxchat.data.attachments.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [BlobBuckets] (`docs/protocols/attachments.md`, "Blob format `nyx-blob-1`"), the ladder of navia-wasm's
 * `blob/buckets.rs`, which the mediator enforces at the upload grant.
 */
class BlobBucketsTest {

    private val cap = NyxBlob.MAX_PADDED_SIZE

    @Test
    fun `should be the ladder table navia-wasm pins`() {
        // The rows of `the_ladder_table_is_the_one_kotlin_and_swift_pin` in navia-wasm's
        // tests/blob.rs; the three change together.
        listOf(
            0L to 65_536L,
            1L to 65_536L,
            65_535L to 65_536L,
            65_536L to 65_536L,
            65_537L to 81_920L,
            81_920L to 81_920L,
            81_921L to 98_304L,
            200_000L to 229_376L,
            1_048_576L to 1_048_576L,
            1_048_577L to 1_310_720L,
            2_097_152L to 2_097_152L,
            10_485_760L to 10_485_760L,
            10_485_761L to 12_582_912L,
            100_000_000L to 100_663_296L,
            100_663_297L to cap,
            cap to cap,
        ).forEach { (length, padded) -> assertEquals("pad($length)", padded, BlobBuckets.pad(length)) }
    }

    @Test
    fun `should match the examples attachments md gives`() {
        assertEquals(81_920L, BlobBuckets.pad(65_537))
        assertEquals(229_376L, BlobBuckets.pad(200_000))
        assertEquals(10_485_760L, BlobBuckets.pad(10_000_000))
    }

    @Test
    fun `should pad an empty file to the floor, so the smallest object is 65 624 bytes`() {
        assertEquals(65_536L, BlobBuckets.pad(0))
        assertEquals(65_624L, NyxBlob.ciphertextSize(BlobBuckets.pad(0)))
    }

    @Test
    fun `should agree with listing the classes for every length up to four mebibytes`() {
        val classes = NyxBlobReference.bucketClasses()
        var next = 0
        for (length in 0L..4 * 1_048_576L) {
            while (classes[next] < length) next++
            assertEquals("pad($length)", classes[next], BlobBuckets.pad(length))
        }
    }

    @Test
    fun `should agree with listing the classes across the whole range and either side of every class`() {
        var length = 0L
        while (length <= cap) {
            assertEquals("pad($length)", NyxBlobReference.bucketed(length), BlobBuckets.pad(length))
            length += 997 + length / 1_000
        }
        for (case in NyxBlobReference.bucketClasses()) {
            for (around in longArrayOf(case - 1, case, case + 1)) {
                if (around in 0..cap) assertEquals("pad($around)", NyxBlobReference.bucketed(around), BlobBuckets.pad(around))
            }
        }
    }

    @Test
    fun `should have 44 classes, four per octave above the floor`() {
        val classes = NyxBlobReference.bucketClasses()

        // 65 536, four per octave from 2^16 to 2^26 where under the cap, and the 100 MiB cap
        assertEquals(44, classes.size)
        assertEquals(65_536L, classes[0])
        assertEquals(listOf(81_920L, 98_304L, 114_688L, 131_072L), classes.subList(1, 5))
        assertEquals(cap, classes.last())
        assertTrue(classes.containsAll(listOf(2_097_152L, 10_485_760L)))
        classes.zipWithNext().forEach { (a, b) -> assertTrue("$a before $b", a < b) }
    }

    @Test
    fun `should give the mediator only objects of the 44 ct_size classes it grants`() {
        // The mediator's table: 72 + padded_size + 16 per 64 KiB chunk, one per class
        val grantable = NyxBlobReference.bucketClasses().map { 72 + it + 16 * ((it + 65_535) / 65_536) }.toSet()
        assertEquals(44, grantable.size)
        assertEquals(65_624L, grantable.min())
        assertEquals(104_883_272L, grantable.max())
        // The example of docs/protocols/attachments.md, "Mediator control frames and transport": 7 chunks of 64 KiB of padded size 458 752
        assertTrue(458_936L in grantable)

        var length = 0L
        while (length <= cap) {
            val objectSize = NyxBlob.ciphertextSize(BlobBuckets.pad(length))
            assertTrue("ct_size $objectSize of $length", objectSize in grantable)
            length += 991 + length / 1_000
        }
        // and a length one byte either side of every class
        for (case in NyxBlobReference.bucketClasses()) {
            for (around in longArrayOf(case - 1, case, case + 1)) {
                if (around in 0..cap) assertTrue("ct_size of $around", NyxBlob.ciphertextSize(BlobBuckets.pad(around)) in grantable)
            }
        }
    }

    @Test
    fun `should never shrink, stay monotonic and add at most a quarter above the floor`() {
        var previous = 0L
        var length = 0L
        while (length <= cap) {
            val padded = BlobBuckets.pad(length)
            assertTrue("pad($length) = $padded shrinks", padded >= length)
            assertTrue("pad($length) = $padded is not monotonic", padded >= previous)
            assertTrue("pad($length) = $padded is above the cap", padded <= cap)
            if (length > BlobBuckets.FLOOR) assertTrue("pad($length) = $padded overhead", (padded - length) * 4 <= length)
            previous = padded
            length += 991 + length / 1_000
        }
    }

    @Test
    fun `should be idempotent and make every class its own padding`() {
        NyxBlobReference.bucketClasses().forEach { assertEquals(it, BlobBuckets.pad(it)) }
        listOf(0L, 1L, 65_537L, 482_113L, 10_000_000L, 104_857_599L).forEach {
            val padded = BlobBuckets.pad(it)
            assertEquals(padded, BlobBuckets.pad(padded))
        }
    }

    @Test
    fun `should leave a length above the cap above it, for the callers' size check to refuse`() {
        assertEquals(cap + 1, BlobBuckets.pad(cap + 1))
        assertEquals(1L shl 40, BlobBuckets.pad(1L shl 40))
        assertEquals(Long.MAX_VALUE, BlobBuckets.pad(Long.MAX_VALUE))
    }

    @Test
    fun `should refuse a negative length`() {
        assertThrows(IllegalArgumentException::class.java) { BlobBuckets.pad(-1) }
    }

    @Test
    fun `the classes a copy may take are its own and the two above, none above the limit`() {
        val mib = 1024L * 1024
        listOf(
            Triple(65_536L, 100 * mib, listOf(65_536L, 81_920L, 98_304L)),
            Triple(8 * mib, 10 * mib, listOf(8 * mib, 10 * mib)),
            Triple(10 * mib, 10 * mib, listOf(10 * mib)),
            Triple(100 * mib, 100 * mib, listOf(100 * mib)),
        ).forEach { (padded, limit, expected) -> assertEquals(expected, BlobBuckets.classesFrom(padded, limit)) }
    }
}
