package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.qr.DesktopQrImageDecoder
import com.nyx.nyxchat.data.qr.QrCodeGenerator
import com.nyx.nyxchat.domain.qr.QrMatrix
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class QrRoundTripTest {
    private val decoder = DesktopQrImageDecoder()

    @Test
    fun `a rendered code reads back as the text it was made from`() {
        for (content in listOf("nyx", "https://nyxchat.co/i/abc?x=1", "Zdravo svete, čšžđć 日本語", "n".repeat(650))) {
            val matrix = QrCodeGenerator().render(content, 400)
            val (argb, side) = pixels(matrix)

            assertEquals(content, decoder.decode(argb, side, side), content.take(12))
        }
    }

    @Test
    fun `a code with light modules on a dark ground reads too`() {
        val matrix = QrCodeGenerator().render("inverted", 300)
        val (argb, side) = pixels(matrix, dark = 0xFFFFFFFF.toInt(), light = 0xFF000000.toInt())

        assertEquals("inverted", decoder.decode(argb, side, side))
    }

    @Test
    fun `a picture without a code reads as nothing`() {
        val blank = IntArray(200 * 200) { if ((it / 7) % 2 == 0) 0xFF202020.toInt() else 0xFFE0E0E0.toInt() }

        assertNull(decoder.decode(blank, 200, 200))
    }

    @Test
    fun `the code has a four module quiet zone and whole pixel modules`() {
        // 21 modules and a quiet zone of 4 on each side is 29 modules, which 7 pixels each fit into 210
        val matrix = QrCodeGenerator().render("quiet", 210)

        assertEquals(29 * 7, matrix.side)
        val firstDark = (0 until matrix.side).first { matrix[it, 4 * 7] }
        assertEquals(4 * 7, firstDark)
    }

    private fun pixels(matrix: QrMatrix, dark: Int = 0xFF000000.toInt(), light: Int = 0xFFFFFFFF.toInt()): Pair<IntArray, Int> =
        IntArray(matrix.side * matrix.side) { if (matrix[it % matrix.side, it / matrix.side]) dark else light } to matrix.side
}
