package com.nyx.nyxchat.data.attachments.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * [Hkdf] against the HMAC-SHA256 test cases of RFC 5869 Appendix A, which no code in this
 * repository produced.
 */
class HkdfTest {

    @Test
    fun `should match RFC 5869 test case 1`() {
        val prk = Hkdf.extract(salt = unhex("000102030405060708090a0b0c"), ikm = unhex("0b".repeat(22)))

        assertArrayEquals(unhex("077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5"), prk)
        assertArrayEquals(
            unhex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"),
            Hkdf.expand(prk, unhex("f0f1f2f3f4f5f6f7f8f9"), 42),
        )
    }

    @Test
    fun `should match RFC 5869 test case 2 with long inputs and three blocks`() {
        val ikm = unhex((0x00..0x4f).joinToString("") { "%02x".format(it) })
        val salt = unhex((0x60..0xaf).joinToString("") { "%02x".format(it) })
        val info = unhex((0xb0..0xff).joinToString("") { "%02x".format(it) })

        val prk = Hkdf.extract(salt = salt, ikm = ikm)

        assertArrayEquals(unhex("06a6b88c5853361a06104c9ceb35b45cef760014904671014a193f40c15fc244"), prk)
        assertArrayEquals(
            unhex(
                "b11e398dc80327a1c8e7f78c596a49344f012eda2d4efad8a050cc4c19afa97c" +
                    "59045a99cac7827271cb41c65e590e09da3275600c2f09b8367793a9aca3db71" +
                    "cc30c58179ec3e87c14c01d5c1f3434f1d87",
            ),
            Hkdf.expand(prk, info, 82),
        )
    }

    @Test
    fun `should match RFC 5869 test case 3 with an empty salt and info`() {
        val prk = Hkdf.extract(salt = ByteArray(0), ikm = unhex("0b".repeat(22)))

        assertArrayEquals(unhex("19ef24a32c717b167f33a91d6f648bdf96596776afdb6377ac434c1c293ccb04"), prk)
        assertArrayEquals(
            unhex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"),
            Hkdf.expand(prk, ByteArray(0), 42),
        )
    }

    @Test
    fun `should refuse a length HKDF cannot produce`() {
        val prk = ByteArray(32)

        assertThrows(IllegalArgumentException::class.java) { Hkdf.expand(prk, ByteArray(0), 0) }
        assertThrows(IllegalArgumentException::class.java) { Hkdf.expand(prk, ByteArray(0), 255 * 32 + 1) }
    }

    private fun unhex(hex: String) = NyxBlobReference.unhex(hex)
}
