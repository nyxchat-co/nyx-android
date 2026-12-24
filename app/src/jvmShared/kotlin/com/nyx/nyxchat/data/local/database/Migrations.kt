package com.nyx.nyxchat.data.local.database

import androidx.room.migration.Migration

/**
 * Every migration of [AppDatabase] from version 35, the first public release's. The phone and the desktop both open the database
 * with this list. A step is `val MIGRATION_35_36 = object : Migration(35, 36)`, above the list and named in it;
 * `scripts/ci-hygiene.sh schema` looks for each by that name.
 */
val MIGRATIONS: Array<Migration> = arrayOf()
