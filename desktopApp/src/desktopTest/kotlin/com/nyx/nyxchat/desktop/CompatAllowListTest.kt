package com.nyx.nyxchat.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class CompatAllowListTest {
    @Test
    fun `the desktop target declares only the six compat names under android, androidx and dagger, plus R and BuildConfig`() {
        val declared = sources().flatMap { declarations(it) }.toSortedSet()

        assertEquals(ALLOWED.toSortedSet(), declared)
    }

    private fun sources(): List<File> =
        listOf("../app/src/desktopMain/kotlin", "../app/build/generated/desktop/ids/kotlin", "../app/build/generated/desktop/buildconfig/kotlin")
            .flatMap { File(it).walkTopDown().filter { f -> f.extension == "kt" }.toList() }

    private fun declarations(file: File): List<String> {
        val text = file.readText()
        val pkg = Regex("""^package ([\w.]+)""", RegexOption.MULTILINE).find(text)!!.groupValues[1]
        val compat = pkg.startsWith("android.") || pkg.startsWith("androidx.") || pkg.startsWith("dagger.") || pkg == "com.nyx.nyxchat"
        if (!compat) return emptyList()
        val modifier = "(?:public|private|internal|protected|inline|annotation|data|enum|sealed|open|abstract|value|const|lateinit|expect|actual|fun)\\s+"
        val top = Regex("^(?:$modifier)*(?:typealias|fun(?:\\s*<[^>]*>)?|class|object|val|var|interface)\\s+(?:<[^>]*>\\s*)?(\\w+)", RegexOption.MULTILINE)
        return top.findAll(text).map { "$pkg.${it.groupValues[1]}" }.toList()
    }

    private companion object {
        val ALLOWED = listOf(
            "com.nyx.nyxchat.R",
            "com.nyx.nyxchat.BuildConfig",
            "androidx.compose.ui.res.stringResource",
            "androidx.compose.ui.res.pluralStringResource",
            "androidx.compose.ui.res.painterResource",
            "androidx.hilt.navigation.compose.hiltViewModel",
            "dagger.hilt.android.lifecycle.HiltViewModel",
        )
    }
}
