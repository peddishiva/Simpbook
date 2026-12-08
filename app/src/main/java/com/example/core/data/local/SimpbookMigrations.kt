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

    /**
     * Schema v2 -> v3 (strictly non-destructive, additive + idempotencyKey backfill):
     * 1. Adds `idempotencyKey` and `serverSyncSeq` to `ledger_accounts`.
     * 2. Backfills `ledger_accounts.idempotencyKey` from existing `sync_queue` entries (preserving
     *    existing account idempotency keys) with deterministic fallback `'acc_create_' || id`
     *    BEFORE creating the unique index.
     * 3. Creates unique index `index_ledger_accounts_idempotencyKey`.
     * 4. Adds `serverSyncSeq` to `ledger_transactions` and `audit_logs`.
     * 5. Adds `lastError` and `serverReceiptId` to `sync_queue`.
     * 6. Creates singleton `sync_metadata` table and seeds row `id = 1` via `INSERT OR IGNORE`.
     *
     * Financial Safety Guarantee:
     * Zero DROP, DELETE, TRUNCATE, or REPLACE statements; zero mutation of any account balance,
     * transaction, audit log, or sync queue record.
     */
    internal val MIGRATION_2_3_STATEMENTS: List<String> = listOf(
        "ALTER TABLE `ledger_accounts` ADD COLUMN `idempotencyKey` TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE `ledger_accounts` ADD COLUMN `serverSyncSeq` INTEGER",
        "UPDATE `ledger_accounts` " +
            "SET `idempotencyKey` = COALESCE(" +
            "(SELECT sq.`idempotencyKey` FROM `sync_queue` AS sq " +
            "WHERE sq.`entityType` = 'ACCOUNT' AND sq.`entityId` = `ledger_accounts`.`id` " +
            "AND TRIM(sq.`idempotencyKey`) != '' ORDER BY sq.`createdAtEpochMs` ASC LIMIT 1), " +
            "'acc_create_' || `ledger_accounts`.`id`" +
            ") WHERE TRIM(`idempotencyKey`) = ''",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_ledger_accounts_idempotencyKey` " +
            "ON `ledger_accounts` (`idempotencyKey`)",
        "ALTER TABLE `ledger_transactions` ADD COLUMN `serverSyncSeq` INTEGER",
        "ALTER TABLE `audit_logs` ADD COLUMN `serverSyncSeq` INTEGER",
        "ALTER TABLE `sync_queue` ADD COLUMN `lastError` TEXT",
        "ALTER TABLE `sync_queue` ADD COLUMN `serverReceiptId` TEXT",
        "CREATE TABLE IF NOT EXISTS `sync_metadata` (" +
            "`id` INTEGER NOT NULL, " +
            "`linkedMerchantId` TEXT, " +
            "`lastPullSyncSeq` INTEGER NOT NULL DEFAULT 0, " +
            "`lastPushEpochMs` INTEGER, " +
            "`lastPullEpochMs` INTEGER, " +
            "`lastVerifiedEpochMs` INTEGER, " +
            "`merchantAccountStatus` TEXT, " +
            "`syncBlockedReason` TEXT, " +
            "PRIMARY KEY(`id`))",
        "INSERT OR IGNORE INTO `sync_metadata` (`id`, `lastPullSyncSeq`) VALUES (1, 0)"
    )

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (sql in MIGRATION_2_3_STATEMENTS) {
                db.execSQL(sql)
            }
        }

        override fun migrate(connection: SQLiteConnection) {
            for (sql in MIGRATION_2_3_STATEMENTS) {
                connection.execSQL(sql)
            }
        }
    }

    /**
     * Schema v3 -> v4 (strictly additive, zero mutation of existing v3 tables):
     * Adds ONLY the `transaction_payments` table with foreign keys to `ledger_transactions`
     * and `ledger_accounts`, unique `idempotencyKey` index, and lookup indices for per-Udhaar
     * and per-account payment queries.
     *
     * Financial Safety Guarantee:
     * Zero DROP, DELETE, TRUNCATE, ALTER, or REPLACE statements; all existing v3 accounts,
     * transactions, audit logs, sync queue entries, and sync metadata remain completely untouched.
     */
    internal val MIGRATION_3_4_STATEMENTS: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS `transaction_payments` (" +
            "`id` TEXT NOT NULL, " +
            "`udhaarTransactionId` TEXT NOT NULL, " +
            "`accountId` TEXT NOT NULL, " +
            "`idempotencyKey` TEXT NOT NULL, " +
            "`amountPaise` INTEGER NOT NULL, " +
            "`paidAtEpochMs` INTEGER NOT NULL, " +
            "`createdAtEpochMs` INTEGER NOT NULL, " +
            "`note` TEXT NOT NULL, " +
            "`isUndone` INTEGER NOT NULL DEFAULT 0, " +
            "`undoneAtEpochMs` INTEGER, " +
            "`undoReason` TEXT, " +
            "PRIMARY KEY(`id`), " +
            "FOREIGN KEY(`udhaarTransactionId`) REFERENCES `ledger_transactions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT, " +
            "FOREIGN KEY(`accountId`) REFERENCES `ledger_accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT)",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_transaction_payments_idempotencyKey` " +
            "ON `transaction_payments` (`idempotencyKey`)",
        "CREATE INDEX IF NOT EXISTS `index_transaction_payments_udhaarTransactionId` " +
            "ON `transaction_payments` (`udhaarTransactionId`)",
        "CREATE INDEX IF NOT EXISTS `index_transaction_payments_accountId` " +
            "ON `transaction_payments` (`accountId`)"
    )

    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (sql in MIGRATION_3_4_STATEMENTS) {
                db.execSQL(sql)
            }
        }

        override fun migrate(connection: SQLiteConnection) {
            for (sql in MIGRATION_3_4_STATEMENTS) {
                connection.execSQL(sql)
            }
        }
    }

    val ALL_MIGRATIONS: Array<Migration> = arrayOf(
        MIGRATION_1_2,
        MIGRATION_2_3,
        MIGRATION_3_4
    )
}
