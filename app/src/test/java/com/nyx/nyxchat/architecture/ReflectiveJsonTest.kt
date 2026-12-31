package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ratchet for JSON written by reflection. Gson takes the names from the fields, and R8 renames those in a
 * release build, so what it writes can be read by no other device, and no debug test sees it. `ConversationMapper`
 * is the one user, with every name spelled out; anything new writes its names itself, as the codecs do.
 */
class ReflectiveJsonTest {

    @Test
    fun `only the participants column is written by reflection`() {
        val users = listOf("ui", "data", "domain").flatMap { LayerSources.scanMainLayer(it, GSON) }.map { it.path }.distinct()

        assertEquals(listOf("data/local/database/mapper/ConversationMapper.kt"), users)
    }

    private companion object {
        val GSON = Regex("""com\.google\.gson\.Gson(Builder)?\b""")
    }
}
