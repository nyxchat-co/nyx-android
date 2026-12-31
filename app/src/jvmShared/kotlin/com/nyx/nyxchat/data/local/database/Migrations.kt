package com.nyx.nyxchat.data.local.database

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/** The picture the user gave a contact gets its own table; nothing that is stored changes. */
val MIGRATION_35_36 = object : Migration(35, 36) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS `contact_pictures` (`conversation_id` TEXT NOT NULL, `jpeg` BLOB NOT NULL, `rev` INTEGER NOT NULL, " +
                "PRIMARY KEY(`conversation_id`), FOREIGN KEY(`conversation_id`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
    }
}

/**
 * Every migration of [AppDatabase] from version 35, the first public release's. The phone and the desktop both open the database
 * with this list. A step is `val MIGRATION_35_36 = object : Migration(35, 36)`, above the list and named in it;
 * `scripts/ci-hygiene.sh schema` looks for each by that name.
 */
val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_35_36)
