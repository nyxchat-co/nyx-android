package com.nyx.nyxchat.data.local.database.transaction

/**
 * Runs a block of database work as one atomic unit.
 *
 * Exists as an interface rather than a direct `AppDatabase.withTransaction` call so repositories
 * stay unit-testable: `withTransaction` needs a real Room instance, and a repository that reaches
 * for one cannot be tested against mocked DAOs.
 */
interface DatabaseTransactionRunner {
    suspend operator fun <R> invoke(block: suspend () -> R): R
}
