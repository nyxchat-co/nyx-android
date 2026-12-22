package com.nyx.nyxchat.ui.login

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The English texts of the log-in screen, as the design writes them. */
class LogInStringsTest {

    @Test
    fun `should spell the fingerprint instruction right`() {
        assertEquals("Touch the fingerprint sensor below\\nto verify your fingerprint.", english()["login_touch_fingerprint_instruction"])
    }

    /** Every `<string>` of the English resources, by name, across all of their files. */
    private fun english(): Map<String, String> {
        val dir = listOf(File("src/main/res/values"), File("app/src/main/res/values")).first { it.isDirectory }
        val factory = DocumentBuilderFactory.newInstance()
        return dir.listFiles { file -> file.name.startsWith("strings") && file.extension == "xml" }.orEmpty()
            .flatMap { file ->
                val nodes = factory.newDocumentBuilder().parse(file).documentElement.getElementsByTagName("string")
                (0 until nodes.length).map { nodes.item(it) as Element }
            }
            .associate { it.getAttribute("name") to it.textContent }
    }
}
