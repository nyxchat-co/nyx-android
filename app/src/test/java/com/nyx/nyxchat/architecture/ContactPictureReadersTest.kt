package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The picture the user gave a contact is theirs alone, and the contact is never sent it. So its bytes have the readers listed here
 * and no other: nothing that writes a frame, a `contact` item, a log line or a notification reaches them. And a contact's picture
 * reference is made by `AvatarRef.ofContact`, so no screen shows theirs where the user chose another.
 */
class ContactPictureReadersTest {

    private fun filesNaming(pattern: String): Set<String> = LayerSources.scanMainLayer("", Regex(pattern))
        .filter { it.kind != "import" }
        .map { it.path.substringAfterLast('/') }
        .toSet()

    @Test
    fun `should read a contact's picture bytes only to show, store and carry them`() {
        assertEquals(
            setOf(
                // The table, its DAO, the database and the two dependency graphs that hand the DAO out
                "AvatarEntities.kt", "ContactPictureDao.kt", "AppDatabase.kt", "Migrations.kt", "DatabaseModule.kt", "DaoModule.kt",
                // The revision, never the bytes
                "ConversationDao.kt",
                // Shown, set by the user, and carried in the archive
                "AvatarFetcher.kt", "ContactRepositoryImpl.kt", "ExportScope.kt",
                // Carried to the account's own devices in a `picture` item, and to nobody else
                "RoomSyncStore.kt",
            ),
            filesNaming("contact_pictures|ContactPictureDao|ContactPictureEntity|contactPictureDao"),
        )
    }

    @Test
    fun `should build a picture reference in one place`() {
        assertEquals(setOf("AvatarRef.kt", "Conversation.kt", "ProfilePictureRepositoryImpl.kt"), filesNaming("\\bAvatarRef\\("))
    }
}
