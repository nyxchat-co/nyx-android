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

/** A queued leave keeps the next admin it names; one queued before names none. */
val MIGRATION_36_37 = object : Migration(36, 37) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE `group_leave_outbox` ADD COLUMN `successor_did` TEXT")
    }
}

/** The main device keeps the closings of its linked devices, in a table of their own that no archive or snapshot carries. */
val MIGRATION_37_38 = object : Migration(37, 38) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS `device_closings` (`did` TEXT NOT NULL, `own_device_id` TEXT NOT NULL, `via` TEXT NOT NULL, `sig` BLOB NOT NULL, `account` INTEGER NOT NULL, `link` INTEGER NOT NULL, `owed_at` INTEGER, PRIMARY KEY(`did`))")
        connection.execSQL("ALTER TABLE `message_control_outbox` ADD COLUMN `removal` INTEGER NOT NULL DEFAULT 0")
    }
}

/**
 * Every migration of [AppDatabase] from version 35, the first public release's. The phone and the desktop both open the database
 * with this list. A step is `val MIGRATION_35_36 = object : Migration(35, 36)`, above the list and named in it;
 * `scripts/ci-hygiene.sh schema` looks for each by that name.
 */
val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_35_36, MIGRATION_36_37, MIGRATION_37_38)
