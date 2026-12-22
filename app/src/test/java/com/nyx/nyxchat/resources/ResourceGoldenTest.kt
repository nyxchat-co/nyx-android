package com.nyx.nyxchat.resources

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * What Android resolves for every string and plural in every locale, kept in src/fixtures/resources so the desktop target can be
 * held to it (`ResourceParityTest` in desktopApp). Run with NYX_WRITE_GOLDEN=1 to rewrite the files after the strings changed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ResourceGoldenTest {
    @Test
    fun `every locale resolves to the golden file`() {
        val write = System.getenv("NYX_WRITE_GOLDEN") == "1"
        for (language in LANGUAGES) {
            RuntimeEnvironment.setQualifiers("+$language")
            val resources = ApplicationProvider.getApplicationContext<Context>().resources
            val lines =
                strings().map { (name, id) -> "s $name=${escape(resources.getString(id))}" } +
                    plurals().flatMap { (name, id) -> QUANTITIES.map { "p $name@$it=${escape(resources.getQuantityString(id, it))}" } }
            val file = File("src/fixtures/resources/$language.golden")
            if (write) file.writeText(lines.joinToString("\n", postfix = "\n"))
            assertEquals("resolved text of $language", file.readLines(), lines)
        }
    }

    private fun strings() = ids(R.string::class.java)

    private fun plurals() = ids(R.plurals::class.java)

    private fun ids(type: Class<*>) = type.fields.map { it.name to it.getInt(null) }.sortedBy { it.first }

    private fun escape(text: String) = text.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")

    private companion object {
        val LANGUAGES = listOf("en", "ar", "de", "es", "fa", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")
        val QUANTITIES = listOf(0, 1, 2, 3, 4, 5, 10, 11, 12, 21, 22, 25, 100, 101, 111, 1_000_000)
    }
}
