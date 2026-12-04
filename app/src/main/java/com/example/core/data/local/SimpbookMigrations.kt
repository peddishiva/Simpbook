package com.example.core.data.local

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.execSQL

/**
 * Explicit, non-destructive Room schema migrations for [SimpbookDatabase].
 *
 * Financial Data Integrity Rules:
 * - Never drop, recreate, or truncate existing financial tables (`ledger_accounts`,
 *   `ledger_transactions`, `audit_logs`, `sync_queue`).
 * - Never use destructive migration fallbacks; every schema version increment MUST provide
 *   an explicit migration verified by automated tests.
 */
object SimpbookMigrations {

    /**
     * Schema v1 -> v2 (strictly additive, zero data mutation):
     * Adds composite query indices matching Simpbook's primary ledger, audit, and sync queries:
     * 1. `ledger_transactions(accountId, transactionDateEpochMs, createdAtEpochMs)`
     * 2. `audit_logs(accountId, timestampEpochMs)`
     * 3. `sync_queue(status, createdAtEpochMs)`
     */
    internal val MIGRATION_1_2_STATEMENTS: List<String> = listOf(
        "CREATE INDEX IF NOT EXISTS `index_ledger_transactions_accountId_transactionDateEpochMs_createdAtEpochMs` " +
            "ON `ledger_transactions` (`accountId`, `transactionDateEpochMs`, `createdAtEpochMs`)",
        "CREATE INDEX IF NOT EXISTS `index_audit_logs_accountId_timestampEpochMs` " +
            "ON `audit_logs` (`accountId`, `timestampEpochMs`)",
        "CREATE INDEX IF NOT EXISTS `index_sync_queue_status_createdAtEpochMs` " +
            "ON `sync_queue` (`status`, `createdAtEpochMs`)"
    )

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (sql in MIGRATION_1_2_STATEMENTS) {
                db.execSQL(sql)
            }
        }

        override fun migrate(connection: SQLiteConnection) {
            for (sql in MIGRATION_1_2_STATEMENTS) {
                connection.execSQL(sql)
            }
        }
    }

    val ALL_MIGRATIONS: Array<Migration> = arrayOf(
        MIGRATION_1_2
    )
}
