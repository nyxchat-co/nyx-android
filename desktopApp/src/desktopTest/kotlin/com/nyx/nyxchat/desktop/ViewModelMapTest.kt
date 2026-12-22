package com.nyx.nyxchat.desktop

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.ui.contactinfo.ContactInfoViewModel
import java.nio.file.Files
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ViewModelMapTest {
    @Test
    fun `the map binds every view model of the shared sources and nothing else`() {
        val bound = testComponent(Files.createTempDirectory("nyx-map").toFile()).viewModelComponentFactory().create(SavedStateHandle()).viewModels.keys
            .map { (it as Class<*>).name }
            .toSortedSet()

        assertEquals(annotatedViewModels().toSortedSet(), bound)
    }

    @Test
    fun `the assisted factories are the one of the contact sheet`() {
        val bound = testComponent(Files.createTempDirectory("nyx-assisted").toFile()).viewModelComponentFactory().create(SavedStateHandle()).assistedFactories

        assertEquals(setOf<Class<*>>(ContactInfoViewModel.Factory::class.java), bound.keys)
        assertTrue(bound.getValue(ContactInfoViewModel.Factory::class.java).get() is ContactInfoViewModel.Factory)
    }

    private fun annotatedViewModels(): List<String> {
        val root = File("../app/src/jvmShared/kotlin")
        val declaration = Regex("""@HiltViewModel\s+(?:\w+\s+)*class\s+(\w+)""")
        return root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val text = file.readText()
            val pkg = Regex("""^package ([\w.]+)""", RegexOption.MULTILINE).find(text)!!.groupValues[1]
            declaration.findAll(text).map { "$pkg.${it.groupValues[1]}" }
        }.toList()
    }
}
