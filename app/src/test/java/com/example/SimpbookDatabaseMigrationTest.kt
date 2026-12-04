package com.example

import androidx.room.RoomOpenDelegate
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.example.core.data.local.AccountEntity
import com.example.core.data.local.AuditLogEntity
import com.example.core.data.local.SimpbookDatabase
import com.example.core.data.local.SimpbookMigrations
import com.example.core.data.local.SyncQueueEntity
import com.example.core.data.local.TransactionEntity
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AuditLogEntry
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncQueueEntry
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Real SQLite 3.x (via [BundledSQLiteDriver]) migration verification suite for [SimpbookDatabase].
 *
 * Verifies:
 * 1. Existing v1 databases upgrade cleanly to v2 via [SimpbookMigrations.MIGRATION_1_2] and pass
 *    Room's generated `SimpbookDatabase_Impl.onValidateSchema(...)` with zero mismatches.
 * 2. Every account, opening balance, 23-item multi-line transaction, backdated record, audit
 *    correction pair, voice transcript, audit log, sync queue entry, and deterministic financial
 *    balance survives the upgrade bit-for-bit intact.
 * 3. Fresh v2 installations create a valid schema that passes Room's schema validator.
 * 4. Exported schema snapshots (`1.json`, `2.json`) and migration invariants contain zero
 *    destructive SQL or missing migration steps.
 */
class SimpbookDatabaseMigrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun obtainRoomOpenDelegate(): RoomOpenDelegate {
        val implClass = Class.forName("com.example.core.data.local.SimpbookDatabase_Impl")
        val instance = implClass.getDeclaredConstructor().newInstance()
        val method = implClass.getDeclaredMethod("createOpenDelegate")
        method.isAccessible = true
        return method.invoke(instance) as RoomOpenDelegate
    }

    private fun createExactV1DatabaseSchema(connection: SQLiteConnection) {
        // Exact v1 DDL captured from Room's generated SimpbookDatabase_Impl v1 / 1.json
        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS `ledger_accounts` (" +
                "`id` TEXT NOT NULL, `pageNumber` INTEGER NOT NULL, `name` TEXT NOT NULL, " +
                "`phoneNumber` TEXT NOT NULL, `accountType` TEXT NOT NULL, " +
                "`openingBalancePaise` INTEGER NOT NULL, `villageOrNotes` TEXT NOT NULL, " +
                "`createdAtEpochMs` INTEGER NOT NULL, `updatedAtEpochMs` INTEGER NOT NULL, " +
                "`syncStatus` TEXT NOT NULL, PRIMARY KEY(`id`))"
        )
        connection.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_ledger_accounts_pageNumber` ON `ledger_accounts` (`pageNumber`)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_ledger_accounts_name` ON `ledger_accounts` (`name`)"
        )

        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS `ledger_transactions` (" +
                "`id` TEXT NOT NULL, `idempotencyKey` TEXT NOT NULL, `accountId` TEXT NOT NULL, " +
                "`type` TEXT NOT NULL, `amountPaise` INTEGER NOT NULL, `itemDescription` TEXT NOT NULL, " +
                "`transactionDateEpochMs` INTEGER NOT NULL, `createdAtEpochMs` INTEGER NOT NULL, " +
                "`isBackdated` INTEGER NOT NULL, `correctsTransactionId` TEXT, `correctionReason` TEXT, " +
                "`isReversedByCorrection` INTEGER NOT NULL, `voiceTranscript` TEXT, " +
                "`syncStatus` TEXT NOT NULL, PRIMARY KEY(`id`))"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_ledger_transactions_accountId` ON `ledger_transactions` (`accountId`)"
        )
        connection.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_ledger_transactions_idempotencyKey` ON `ledger_transactions` (`idempotencyKey`)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_ledger_transactions_transactionDateEpochMs` ON `ledger_transactions` (`transactionDateEpochMs`)"
        )

        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS `audit_logs` (" +
                "`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `transactionId` TEXT NOT NULL, " +
                "`actionType` TEXT NOT NULL, `summary` TEXT NOT NULL, `previousAmountPaise` INTEGER, " +
                "`newAmountPaise` INTEGER NOT NULL, `timestampEpochMs` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_audit_logs_accountId` ON `audit_logs` (`accountId`)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_audit_logs_transactionId` ON `audit_logs` (`transactionId`)"
        )

        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS `sync_queue` (" +
                "`id` TEXT NOT NULL, `entityType` TEXT NOT NULL, `entityId` TEXT NOT NULL, " +
                "`idempotencyKey` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                "`retryCount` INTEGER NOT NULL, `lastAttemptEpochMs` INTEGER, " +
                "`createdAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        connection.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_sync_queue_idempotencyKey` ON `sync_queue` (`idempotencyKey`)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sync_queue_status` ON `sync_queue` (`status`)"
        )

        connection.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        connection.execSQL(
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'f60b90dcea4b641d000383697f8a4b77')"
        )
        connection.execSQL("PRAGMA user_version = 1")
    }

    private fun insertAccount(connection: SQLiteConnection, account: AccountEntity) {
        connection.prepare(
            "INSERT INTO ledger_accounts " +
                "(id, pageNumber, name, phoneNumber, accountType, openingBalancePaise, villageOrNotes, createdAtEpochMs, updatedAtEpochMs, syncStatus) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
        ).use { stmt ->
            stmt.bindText(1, account.id)
            stmt.bindLong(2, account.pageNumber.toLong())
            stmt.bindText(3, account.name)
            stmt.bindText(4, account.phoneNumber)
            stmt.bindText(5, account.accountType)
            stmt.bindLong(6, account.openingBalancePaise)
            stmt.bindText(7, account.villageOrNotes)
            stmt.bindLong(8, account.createdAtEpochMs)
            stmt.bindLong(9, account.updatedAtEpochMs)
            stmt.bindText(10, account.syncStatus)
            stmt.step()
        }
    }

    private fun insertTransaction(connection: SQLiteConnection, tx: TransactionEntity) {
        connection.prepare(
            "INSERT INTO ledger_transactions " +
                "(id, idempotencyKey, accountId, type, amountPaise, itemDescription, transactionDateEpochMs, createdAtEpochMs, isBackdated, correctsTransactionId, correctionReason, isReversedByCorrection, voiceTranscript, syncStatus) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
        ).use { stmt ->
            stmt.bindText(1, tx.id)
            stmt.bindText(2, tx.idempotencyKey)
            stmt.bindText(3, tx.accountId)
            stmt.bindText(4, tx.type)
            stmt.bindLong(5, tx.amountPaise)
            stmt.bindText(6, tx.itemDescription)
            stmt.bindLong(7, tx.transactionDateEpochMs)
            stmt.bindLong(8, tx.createdAtEpochMs)
            stmt.bindLong(9, if (tx.isBackdated) 1L else 0L)
            if (tx.correctsTransactionId != null) stmt.bindText(10, tx.correctsTransactionId) else stmt.bindNull(10)
            if (tx.correctionReason != null) stmt.bindText(11, tx.correctionReason) else stmt.bindNull(11)
            stmt.bindLong(12, if (tx.isReversedByCorrection) 1L else 0L)
            if (tx.voiceTranscript != null) stmt.bindText(13, tx.voiceTranscript) else stmt.bindNull(13)
            stmt.bindText(14, tx.syncStatus)
            stmt.step()
        }
    }

    private fun insertAuditLog(connection: SQLiteConnection, log: AuditLogEntity) {
        connection.prepare(
            "INSERT INTO audit_logs " +
                "(id, accountId, transactionId, actionType, summary, previousAmountPaise, newAmountPaise, timestampEpochMs) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
        ).use { stmt ->
            stmt.bindText(1, log.id)
            stmt.bindText(2, log.accountId)
            stmt.bindText(3, log.transactionId)
            stmt.bindText(4, log.actionType)
            stmt.bindText(5, log.summary)
            if (log.previousAmountPaise != null) stmt.bindLong(6, log.previousAmountPaise) else stmt.bindNull(6)
            stmt.bindLong(7, log.newAmountPaise)
            stmt.bindLong(8, log.timestampEpochMs)
            stmt.step()
        }
    }

    private fun insertSyncQueue(connection: SQLiteConnection, entry: SyncQueueEntity) {
        connection.prepare(
            "INSERT INTO sync_queue " +
                "(id, entityType, entityId, idempotencyKey, payloadJson, status, retryCount, lastAttemptEpochMs, createdAtEpochMs) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
        ).use { stmt ->
            stmt.bindText(1, entry.id)
            stmt.bindText(2, entry.entityType)
            stmt.bindText(3, entry.entityId)
            stmt.bindText(4, entry.idempotencyKey)
            stmt.bindText(5, entry.payloadJson)
            stmt.bindText(6, entry.status)
            stmt.bindLong(7, entry.retryCount.toLong())
            if (entry.lastAttemptEpochMs != null) stmt.bindLong(8, entry.lastAttemptEpochMs) else stmt.bindNull(8)
            stmt.bindLong(9, entry.createdAtEpochMs)
            stmt.step()
        }
    }

    private fun readAllAccounts(connection: SQLiteConnection): List<LedgerAccount> {
        val list = mutableListOf<LedgerAccount>()
        connection.prepare("SELECT * FROM ledger_accounts ORDER BY pageNumber ASC").use { stmt ->
            while (stmt.step()) {
                list += AccountEntity(
                    id = stmt.getText(0),
                    pageNumber = stmt.getLong(1).toInt(),
                    name = stmt.getText(2),
                    phoneNumber = stmt.getText(3),
                    accountType = stmt.getText(4),
                    openingBalancePaise = stmt.getLong(5),
                    villageOrNotes = stmt.getText(6),
                    createdAtEpochMs = stmt.getLong(7),
                    updatedAtEpochMs = stmt.getLong(8),
                    syncStatus = stmt.getText(9)
                ).toDomain()
            }
        }
        return list
    }

    private fun readAllTransactions(connection: SQLiteConnection): List<LedgerTransaction> {
        val list = mutableListOf<LedgerTransaction>()
        connection.prepare(
            "SELECT * FROM ledger_transactions ORDER BY transactionDateEpochMs ASC, createdAtEpochMs ASC"
        ).use { stmt ->
            while (stmt.step()) {
                list += TransactionEntity(
                    id = stmt.getText(0),
                    idempotencyKey = stmt.getText(1),
                    accountId = stmt.getText(2),
                    type = stmt.getText(3),
                    amountPaise = stmt.getLong(4),
                    itemDescription = stmt.getText(5),
                    transactionDateEpochMs = stmt.getLong(6),
                    createdAtEpochMs = stmt.getLong(7),
                    isBackdated = stmt.getLong(8) != 0L,
                    correctsTransactionId = if (stmt.isNull(9)) null else stmt.getText(9),
                    correctionReason = if (stmt.isNull(10)) null else stmt.getText(10),
                    isReversedByCorrection = stmt.getLong(11) != 0L,
                    voiceTranscript = if (stmt.isNull(12)) null else stmt.getText(12),
                    syncStatus = stmt.getText(13)
                ).toDomain()
            }
        }
        return list
    }

    private fun readAllAuditLogs(connection: SQLiteConnection): List<AuditLogEntry> {
        val list = mutableListOf<AuditLogEntry>()
        connection.prepare("SELECT * FROM audit_logs ORDER BY timestampEpochMs DESC").use { stmt ->
            while (stmt.step()) {
                list += AuditLogEntity(
                    id = stmt.getText(0),
                    accountId = stmt.getText(1),
                    transactionId = stmt.getText(2),
                    actionType = stmt.getText(3),
                    summary = stmt.getText(4),
                    previousAmountPaise = if (stmt.isNull(5)) null else stmt.getLong(5),
                    newAmountPaise = stmt.getLong(6),
                    timestampEpochMs = stmt.getLong(7)
                ).toDomain()
            }
        }
        return list
    }

    private fun readAllSyncQueue(connection: SQLiteConnection): List<SyncQueueEntry> {
        val list = mutableListOf<SyncQueueEntry>()
        connection.prepare("SELECT * FROM sync_queue ORDER BY createdAtEpochMs DESC").use { stmt ->
            while (stmt.step()) {
                list += SyncQueueEntity(
                    id = stmt.getText(0),
                    entityType = stmt.getText(1),
                    entityId = stmt.getText(2),
                    idempotencyKey = stmt.getText(3),
                    payloadJson = stmt.getText(4),
                    status = stmt.getText(5),
                    retryCount = stmt.getLong(6).toInt(),
                    lastAttemptEpochMs = if (stmt.isNull(7)) null else stmt.getLong(7),
                    createdAtEpochMs = stmt.getLong(8)
                ).toDomain()
            }
        }
        return list
    }

    private fun readIndexNames(connection: SQLiteConnection): Set<String> {
        val names = mutableSetOf<String>()
        connection.prepare("SELECT name FROM sqlite_master WHERE type = 'index'").use { stmt ->
            while (stmt.step()) {
                names += stmt.getText(0)
            }
        }
        return names
    }

    @Test
    fun `existing v1 database upgrades safely to v2 preserving all accounts, itemized records, audit logs, sync queue, and financial balances`() {
        val dbFile = tempFolder.newFile("simpbook_v1_upgrade.db")
        val driver = BundledSQLiteDriver()

        val itemized23Lines = buildString {
            append("Groceries")
            for (i in 1..23) {
                append("\n$i. Item $i — 1 kg — ₹26")
            }
        }

        val customerEntity = AccountEntity(
            id = "acc_ravi",
            pageNumber = 1,
            name = "Ravi Kumar",
            phoneNumber = "9848012345",
            accountType = AccountType.CUSTOMER.name,
            openingBalancePaise = 250_00L,
            villageOrNotes = "Gandhi Nagar",
            createdAtEpochMs = 1_764_547_200_000L,
            updatedAtEpochMs = 1_764_720_000_000L,
            syncStatus = SyncStatus.PENDING.name
        )
        val supplierEntity = AccountEntity(
            id = "acc_traders",
            pageNumber = 2,
            name = "Ravi Traders",
            phoneNumber = "9849098765",
            accountType = AccountType.SUPPLIER.name,
            openingBalancePaise = 1000_00L,
            villageOrNotes = "Wholesale Market",
            createdAtEpochMs = 1_764_547_200_000L,
            updatedAtEpochMs = 1_764_720_000_000L,
            syncStatus = SyncStatus.SYNCED.name
        )

        val v1Transactions = listOf(
            TransactionEntity(
                id = "tx_c1_23items",
                idempotencyKey = "idem_c1",
                accountId = customerEntity.id,
                type = TransactionType.CREDIT_GIVEN.name,
                amountPaise = 599_00L,
                itemDescription = itemized23Lines,
                transactionDateEpochMs = 1_764_547_200_000L,
                createdAtEpochMs = 1_764_547_200_000L,
                isBackdated = false,
                correctsTransactionId = null,
                correctionReason = null,
                isReversedByCorrection = false,
                voiceTranscript = null,
                syncStatus = SyncStatus.PENDING.name
            ),
            TransactionEntity(
                id = "tx_c2_orig",
                idempotencyKey = "idem_c2",
                accountId = customerEntity.id,
                type = TransactionType.CREDIT_GIVEN.name,
                amountPaise = 500_00L,
                itemDescription = "Atta & Dal",
                transactionDateEpochMs = 1_764_633_600_000L,
                createdAtEpochMs = 1_764_633_600_000L,
                isBackdated = false,
                correctsTransactionId = null,
                correctionReason = null,
                isReversedByCorrection = true,
                voiceTranscript = "Ravi 500 udhaar",
                syncStatus = SyncStatus.PENDING.name
            ),
            TransactionEntity(
                id = "tx_c3_corr",
                idempotencyKey = "idem_c3",
                accountId = customerEntity.id,
                type = TransactionType.CREDIT_GIVEN.name,
                amountPaise = 450_00L,
                itemDescription = "Atta & Dal (Corrected)",
                transactionDateEpochMs = 1_764_633_600_000L,
                createdAtEpochMs = 1_764_633_700_000L,
                isBackdated = false,
                correctsTransactionId = "tx_c2_orig",
                correctionReason = "Kirana loyalty discount",
                isReversedByCorrection = false,
                voiceTranscript = null,
                syncStatus = SyncStatus.PENDING.name
            ),
            TransactionEntity(
                id = "tx_c4_backdated_jama",
                idempotencyKey = "idem_c4",
                accountId = customerEntity.id,
                type = TransactionType.PAYMENT_RECEIVED.name,
                amountPaise = 200_00L,
                itemDescription = "Cash Jama",
                transactionDateEpochMs = 1_764_633_500_000L,
                createdAtEpochMs = 1_764_720_000_000L,
                isBackdated = true,
                correctsTransactionId = null,
                correctionReason = null,
                isReversedByCorrection = false,
                voiceTranscript = "Ravi paid 200 rupees yesterday",
                syncStatus = SyncStatus.PENDING.name
            ),
            TransactionEntity(
                id = "tx_s1_purchase",
                idempotencyKey = "idem_s1",
                accountId = supplierEntity.id,
                type = TransactionType.SUPPLIER_PURCHASE.name,
                amountPaise = 5000_00L,
                itemDescription = "Sona Masoori Rice 5 Bags",
                transactionDateEpochMs = 1_764_547_200_000L,
                createdAtEpochMs = 1_764_547_200_000L,
                isBackdated = false,
                correctsTransactionId = null,
                correctionReason = null,
                isReversedByCorrection = false,
                voiceTranscript = null,
                syncStatus = SyncStatus.SYNCED.name
            ),
            TransactionEntity(
                id = "tx_s2_payment",
                idempotencyKey = "idem_s2",
                accountId = supplierEntity.id,
                type = TransactionType.SUPPLIER_PAYMENT.name,
                amountPaise = 2500_00L,
                itemDescription = "UPI Settlement",
                transactionDateEpochMs = 1_764_720_000_000L,
                createdAtEpochMs = 1_764_720_000_000L,
                isBackdated = false,
                correctsTransactionId = null,
                correctionReason = null,
                isReversedByCorrection = false,
                voiceTranscript = null,
                syncStatus = SyncStatus.PENDING.name
            )
        )

        val v1AuditLogs = listOf(
            AuditLogEntity(
                id = "aud_1",
                accountId = customerEntity.id,
                transactionId = "tx_c1_23items",
                actionType = "CREATED",
                summary = "Recorded ₹599 Udhaar",
                previousAmountPaise = null,
                newAmountPaise = 599_00L,
                timestampEpochMs = 1_764_547_200_000L
            ),
            AuditLogEntity(
                id = "aud_2",
                accountId = customerEntity.id,
                transactionId = "tx_c3_corr",
                actionType = "CORRECTED",
                summary = "Corrected ₹500 to ₹450: Kirana loyalty discount",
                previousAmountPaise = 500_00L,
                newAmountPaise = 450_00L,
                timestampEpochMs = 1_764_633_700_000L
            ),
            AuditLogEntity(
                id = "aud_3",
                accountId = supplierEntity.id,
                transactionId = "tx_s2_payment",
                actionType = "CREATED",
                summary = "Recorded ₹2,500 Supplier Payment",
                previousAmountPaise = null,
                newAmountPaise = 2500_00L,
                timestampEpochMs = 1_764_720_000_000L
            )
        )

        val v1SyncEntries = listOf(
            SyncQueueEntity(
                id = "sync_1",
                entityType = "ACCOUNT",
                entityId = customerEntity.id,
                idempotencyKey = "acc_create_ravi",
                payloadJson = """{"id":"acc_ravi"}""",
                status = SyncStatus.PENDING.name,
                retryCount = 0,
                lastAttemptEpochMs = null,
                createdAtEpochMs = 1_764_547_200_000L
            ),
            SyncQueueEntity(
                id = "sync_2",
                entityType = "TRANSACTION",
                entityId = "tx_c1_23items",
                idempotencyKey = "idem_c1",
                payloadJson = """{"id":"tx_c1_23items","amountPaise":59900}""",
                status = SyncStatus.FAILED.name,
                retryCount = 2,
                lastAttemptEpochMs = 1_764_633_800_000L,
                createdAtEpochMs = 1_764_547_200_000L
            ),
            SyncQueueEntity(
                id = "sync_3",
                entityType = "TRANSACTION",
                entityId = "tx_s1_purchase",
                idempotencyKey = "idem_s1",
                payloadJson = """{"id":"tx_s1_purchase","amountPaise":500000}""",
                status = SyncStatus.SYNCED.name,
                retryCount = 1,
                lastAttemptEpochMs = 1_764_547_300_000L,
                createdAtEpochMs = 1_764_547_200_000L
            )
        )

        // 1. Seed real SQLite v1 database and compute pre-migration snapshots
        val accountsBefore: List<LedgerAccount>
        val transactionsBefore: List<LedgerTransaction>
        val auditLogsBefore: List<AuditLogEntry>
        val syncQueueBefore: List<SyncQueueEntry>

        driver.open(dbFile.absolutePath).use { conn ->
            createExactV1DatabaseSchema(conn)
            insertAccount(conn, customerEntity)
            insertAccount(conn, supplierEntity)
            v1Transactions.forEach { insertTransaction(conn, it) }
            v1AuditLogs.forEach { insertAuditLog(conn, it) }
            v1SyncEntries.forEach { insertSyncQueue(conn, it) }

            accountsBefore = readAllAccounts(conn)
            transactionsBefore = readAllTransactions(conn)
            auditLogsBefore = readAllAuditLogs(conn)
            syncQueueBefore = readAllSyncQueue(conn)
        }

        val customerBefore = accountsBefore.first { it.id == "acc_ravi" }
        val supplierBefore = accountsBefore.first { it.id == "acc_traders" }
        val customerTxsBefore = transactionsBefore.filter { it.accountId == customerBefore.id }
        val supplierTxsBefore = transactionsBefore.filter { it.accountId == supplierBefore.id }

        val customerBalanceBefore = FinancialCalculator.calculateAccountBalance(customerBefore, customerTxsBefore)
        val supplierBalanceBefore = FinancialCalculator.calculateAccountBalance(supplierBefore, supplierTxsBefore)
        val customerRunningBefore = FinancialCalculator.calculateRunningBalances(
            customerBefore.openingBalancePaise,
            FinancialCalculator.sortChronological(customerTxsBefore)
        )
        val supplierRunningBefore = FinancialCalculator.calculateRunningBalances(
            supplierBefore.openingBalancePaise,
            FinancialCalculator.sortChronological(supplierTxsBefore)
        )

        // Expected pre-migration balances:
        // Customer: 250 + 599 + 450 - 200 = ₹1,099 (109,900 paise)
        // Supplier: 1000 + 5000 - 2500 = ₹3,500 (350,000 paise)
        assertEquals(1099_00L, customerBalanceBefore.netBalancePaise)
        assertEquals(3500_00L, supplierBalanceBefore.netBalancePaise)

        // 2. Run explicit MIGRATION_1_2 on the real v1 SQLite database and validate against Room v2
        val openDelegate = obtainRoomOpenDelegate()
        assertEquals(2, openDelegate.version)

        driver.open(dbFile.absolutePath).use { conn ->
            SimpbookMigrations.MIGRATION_1_2.migrate(conn)
            conn.execSQL("PRAGMA user_version = 2")

            // Room's actual generated schema validator MUST accept the migrated database verbatim
            val validation = openDelegate.onValidateSchema(conn)
            assertTrue(
                "Room v2 schema validation failed after MIGRATION_1_2: ${validation.expectedFoundMsg}",
                validation.isValid
            )

            // Re-running MIGRATION_1_2 must be idempotent and non-destructive
            SimpbookMigrations.MIGRATION_1_2.migrate(conn)
            val secondValidation = openDelegate.onValidateSchema(conn)
            assertTrue(secondValidation.isValid)

            // Verify all 3 new composite indices exist in sqlite_master
            val indices = readIndexNames(conn)
            assertTrue(
                "index_ledger_transactions_accountId_transactionDateEpochMs_createdAtEpochMs" in indices
            )
            assertTrue("index_audit_logs_accountId_timestampEpochMs" in indices)
            assertTrue("index_sync_queue_status_createdAtEpochMs" in indices)

            // Verify ZERO records lost or modified across all 4 tables
            val accountsAfter = readAllAccounts(conn)
            val transactionsAfter = readAllTransactions(conn)
            val auditLogsAfter = readAllAuditLogs(conn)
            val syncQueueAfter = readAllSyncQueue(conn)

            assertEquals(accountsBefore, accountsAfter)
            assertEquals(transactionsBefore, transactionsAfter)
            assertEquals(auditLogsBefore, auditLogsAfter)
            assertEquals(syncQueueBefore, syncQueueAfter)

            // Verify itemized 23-product description survived intact
            val upgraded23ItemTx = transactionsAfter.first { it.id == "tx_c1_23items" }
            assertEquals(itemized23Lines, upgraded23ItemTx.itemDescription)

            // Verify deterministic financial balances and running totals are bit-for-bit identical
            val customerAfter = accountsAfter.first { it.id == "acc_ravi" }
            val supplierAfter = accountsAfter.first { it.id == "acc_traders" }
            val customerTxsAfter = transactionsAfter.filter { it.accountId == customerAfter.id }
            val supplierTxsAfter = transactionsAfter.filter { it.accountId == supplierAfter.id }

            assertEquals(
                customerBalanceBefore,
                FinancialCalculator.calculateAccountBalance(customerAfter, customerTxsAfter)
            )
            assertEquals(
                supplierBalanceBefore,
                FinancialCalculator.calculateAccountBalance(supplierAfter, supplierTxsAfter)
            )
            assertEquals(
                customerRunningBefore,
                FinancialCalculator.calculateRunningBalances(
                    customerAfter.openingBalancePaise,
                    FinancialCalculator.sortChronological(customerTxsAfter)
                )
            )
            assertEquals(
                supplierRunningBefore,
                FinancialCalculator.calculateRunningBalances(
                    supplierAfter.openingBalancePaise,
                    FinancialCalculator.sortChronological(supplierTxsAfter)
                )
            )
        }
    }

    @Test
    fun `fresh v2 installation creates valid schema passing Room validation and stores ledger records accurately`() {
        val dbFile = tempFolder.newFile("simpbook_v2_fresh.db")
        val driver = BundledSQLiteDriver()
        val openDelegate = obtainRoomOpenDelegate()

        driver.open(dbFile.absolutePath).use { conn ->
            openDelegate.createAllTables(conn)
            conn.execSQL("PRAGMA user_version = 2")

            val validation = openDelegate.onValidateSchema(conn)
            assertTrue(
                "Fresh v2 schema failed Room validation: ${validation.expectedFoundMsg}",
                validation.isValid
            )

            val freshAccount = AccountEntity(
                id = "acc_fresh",
                pageNumber = 1,
                name = "Lakshmi Store",
                phoneNumber = "9000011111",
                accountType = AccountType.CUSTOMER.name,
                openingBalancePaise = 100_00L,
                villageOrNotes = "Station Road",
                createdAtEpochMs = 1_764_720_000_000L,
                updatedAtEpochMs = 1_764_720_000_000L,
                syncStatus = SyncStatus.PENDING.name
            )
            val freshTx = TransactionEntity(
                id = "tx_fresh_1",
                idempotencyKey = "idem_fresh_1",
                accountId = freshAccount.id,
                type = TransactionType.CREDIT_GIVEN.name,
                amountPaise = 350_50L,
                itemDescription = "Sugar 5 kg",
                transactionDateEpochMs = 1_764_720_000_000L,
                createdAtEpochMs = 1_764_720_000_000L,
                isBackdated = false,
                correctsTransactionId = null,
                correctionReason = null,
                isReversedByCorrection = false,
                voiceTranscript = null,
                syncStatus = SyncStatus.PENDING.name
            )
            insertAccount(conn, freshAccount)
            insertTransaction(conn, freshTx)

            val accounts = readAllAccounts(conn)
            val transactions = readAllTransactions(conn)
            assertEquals(1, accounts.size)
            assertEquals(1, transactions.size)

            val balance = FinancialCalculator.calculateAccountBalance(accounts.first(), transactions)
            assertEquals(450_50L, balance.netBalancePaise)
        }
    }

    @Test
    fun `schema history files exist, migrations are contiguous, and zero destructive SQL is permitted`() {
        assertEquals(2, SimpbookDatabase.SCHEMA_VERSION)

        val sortedMigrations = SimpbookMigrations.ALL_MIGRATIONS.sortedBy { it.startVersion }
        assertEquals(1, sortedMigrations.first().startVersion)
        assertEquals(SimpbookDatabase.SCHEMA_VERSION, sortedMigrations.last().endVersion)
        for (i in 0 until sortedMigrations.lastIndex) {
            assertEquals(sortedMigrations[i].endVersion, sortedMigrations[i + 1].startVersion)
        }

        val forbiddenPatterns = listOf("DROP TABLE", "DELETE FROM", "TRUNCATE", "REPLACE INTO")
        for (sql in SimpbookMigrations.MIGRATION_1_2_STATEMENTS) {
            val upper = sql.uppercase()
            for (forbidden in forbiddenPatterns) {
                assertFalse("Forbidden destructive SQL '$forbidden' found in migration: $sql", forbidden in upper)
            }
        }

        // Verify exported Room schema snapshots exist on disk for both v1 and v2
        val schemaDir = File("schemas/com.example.core.data.local.SimpbookDatabase")
        val v1Schema = File(schemaDir, "1.json")
        val v2Schema = File(schemaDir, "2.json")
        assertTrue("Expected exported Room schema v1 at ${v1Schema.absolutePath}", v1Schema.exists())
        assertTrue("Expected exported Room schema v2 at ${v2Schema.absolutePath}", v2Schema.exists())
        assertTrue(v1Schema.readText().contains("\"version\": 1"))
        assertTrue(v2Schema.readText().contains("\"version\": 2"))
        assertTrue(
            v2Schema.readText().contains(
                "index_ledger_transactions_accountId_transactionDateEpochMs_createdAtEpochMs"
            )
        )
    }
}
