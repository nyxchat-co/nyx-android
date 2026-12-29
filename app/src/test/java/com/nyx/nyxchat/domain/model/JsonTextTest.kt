package com.nyx.nyxchat.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class JsonTextTest {

    private fun nested(levels: Int, before: String = "") = """{"a":$before""" + "[".repeat(levels - 1) + "]".repeat(levels - 1) + "}"

    @Test
    fun `an object is read up to the limits`() {
        assertEquals(1, JsonText.objectOf(nested(JsonText.MAX_DEPTH))?.length())
        assertNull(JsonText.objectOf(nested(JsonText.MAX_DEPTH + 1)))
        assertNull(JsonText.objectOf(nested(100_000)))

        // The object itself and the array are two of them
        fun wide(objects: Int) = """{"a":[""" + "{},".repeat(objects) + "0]}"
        assertEquals(1, JsonText.objectOf(wide(JsonText.MAX_CONTAINERS - 2))?.length())
        assertNull(JsonText.objectOf(wide(JsonText.MAX_CONTAINERS - 1)))
    }

    @Test
    fun `brackets inside a string do not count`() {
        val brackets = "[".repeat(1_000)
        assertEquals(brackets, JsonText.objectOf("""{"a":"$brackets","b":[1,-2.5e+3,true,null,"\"["]}""")?.getString("a"))

        for (opening in listOf("[b\"c,", "[1\",", "[true\",", "['\"',", "[/*\"*/", "[#\"\n", "[\u2003\",")) {
            assertNull(opening, JsonText.objectOf("""{"a":$opening""" + "[".repeat(100_000)))
        }
    }

    @Test
    fun `text that holds no object is none`() {
        for (text in listOf("", "hi", "[1]", "null", """{"a":""", """{"a":"\uzzzz"}""")) assertNull(text, JsonText.objectOf(text))
    }
}
