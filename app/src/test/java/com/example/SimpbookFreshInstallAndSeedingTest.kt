package com.example

import androidx.room.RoomOpenDelegate
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.example.core.data.local.AccountEntity
import com.example.core.data.local.AuditLogEntity
import com.example.core.data.local.SimpbookDao
import com.example.core.data.local.SimpbookDatabase_Impl
import com.example.core.data.local.SyncQueueEntity
import com.example.core.data.local.TransactionEntity
import com.example.core.data.repository.LedgerRepositoryImpl
import com.example.ui.adapter.SimpbookUiStateMapper
import com.example.ui.viewmodel.SimpbookUiState
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Verifies Step 5 requirements on real on-disk SQLite 3.x (`BundledSQLiteDriver` + Room v2 schema):
 * 1. Fresh installations start completely empty (0 accounts, 0 transactions, 0 audit logs, 0 sync rows)
 *    and map cleanly to empty-state UI for a new merchant.
 * 2. User-created accounts, transactions, audit logs, sync queue items, and balances survive full
 *    database close/reopen (app restart) untouched without any automatic seeding or reset.
 * 3. Development demo seeding is strictly rejected in production (`isDebugBuild = false`) and on
 *    any non-empty ledger, and only executes when explicitly invoked on an empty debug ledger.
 */
class SimpbookFreshInstallAndSeedingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val baseEpochMs = 1_765_000_000_000L

    @Test
    fun `fresh installation starts genuinely empty with zero seeded records and clean empty-state UI`() = runBlocking {
        val dbFile = File(tempFolder.newFolder("fresh_install"), "simpbook_fresh.db")
        val conn = openFreshRoomV2Database(dbFile)
        try {
            val dao = PersistentTestDao(conn)
            val repository = LedgerRepositoryImpl(dao = dao, clock = { baseEpochMs })

            val accounts = repository.observeAllAccounts().first()
            val transactions = repository.observeAllTransactions().first()
            val syncQueue = repository.observeSyncQueue().first()

            assertTrue("Fresh install must have 0 accounts", accounts.isEmpty())
            assertTrue("Fresh install must have 0 transactions", transactions.isEmpty())
            assertTrue("Fresh install must have 0 sync queue entries", syncQueue.isEmpty())
            assertEquals(0L, queryCount(conn, "audit_logs"))

            // Verify empty-state UI mapping produces a valid empty state with no crash or placeholder accounts
            val mappedUi = SimpbookUiStateMapper.mapToSharedUiState(
                SimpbookUiState(
                    isLoading = false,
                    accounts = accounts,
                    syncQueue = syncQueue,
                    isDebugBuild = false
                )
            )
            assertFalse(mappedUi.isLoading)
            assertTrue(mappedUi.pages.isEmpty())
            assertNull(mappedUi.currentPage)
            assertEquals(0, mappedUi.pendingSyncCount)
            assertFalse(mappedUi.isDebugBuild)
        } finally {
            conn.close()
        }
    }

    @Test
    fun `existing user-created records survive app restarts untouched without automatic seeding`() = runBlocking {
        val dbFile = File(tempFolder.newFolder("restart_persistence"), "simpbook_user.db")

        // Launch 1: New merchant creates their own first account and records transactions
        val createdAccountId: String
        val tx1Id: String
        val tx2Id: String
        val connLaunch1 = openFreshRoomV2Database(dbFile)
        try {
            val repoLaunch1 = LedgerRepositoryImpl(
                dao = PersistentTestDao(connLaunch1),
                clock = { baseEpochMs }
            )

            val account = repoLaunch1.createAccount(
                name = "Venkatesh Kirana Buyer",
                phoneNumber = "9848099887",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = FinancialCalculator.rupeesToPaise(150),
                villageOrNotes = "Station Road"
            ).getOrThrow()
            createdAccountId = account.id
            assertEquals(1, account.pageNumber)

            val tx1 = repoLaunch1.recordConfirmedTransaction(
                accountId = account.id,
                idempotencyKey = "user_tx_1",
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = FinancialCalculator.rupeesToPaise(820, 50),
                itemDescription = "Rice 10kg & Oil 2L",
                transactionDateEpochMs = baseEpochMs,
                isBackdated = false,
                voiceTranscript = null
            ).getOrThrow()
            tx1Id = tx1.id

            val tx2 = repoLaunch1.recordConfirmedTransaction(
                accountId = account.id,
                idempotencyKey = "user_tx_2",
                type = TransactionType.PAYMENT_RECEIVED,
                amountPaise = FinancialCalculator.rupeesToPaise(300),
                itemDescription = "UPI payment",
                transactionDateEpochMs = baseEpochMs + 60_000L,
                isBackdated = false,
                voiceTranscript = null
            ).getOrThrow()
            tx2Id = tx2.id
        } finally {
            connLaunch1.close()
        }

        // Launch 2 (simulated app restart): Re-open the exact same SQLite file with a new repository
        val connLaunch2 = BundledSQLiteDriver().open(dbFile.absolutePath)
        try {
            val repoLaunch2 = LedgerRepositoryImpl(
                dao = PersistentTestDao(connLaunch2),
                clock = { baseEpochMs + 86_400_000L }
            )

            val accountsAfterRestart = repoLaunch2.observeAllAccounts().first()
            assertEquals("Only the merchant's real account must exist after restart", 1, accountsAfterRestart.size)
            val savedAccount = accountsAfterRestart.single()
            assertEquals(createdAccountId, savedAccount.id)
            assertEquals("Venkatesh Kirana Buyer", savedAccount.name)
            assertEquals(1, savedAccount.pageNumber)
            assertEquals(15_000L, savedAccount.openingBalancePaise)

            val txsAfterRestart = repoLaunch2.observeTransactionsForAccount(createdAccountId).first()
            assertEquals(2, txsAfterRestart.size)
            assertEquals(tx1Id, txsAfterRestart[0].id)
            assertEquals(tx2Id, txsAfterRestart[1].id)

            // ₹150.00 + ₹820.50 - ₹300.00 = ₹670.50 (67,050 paise)
            val balance = FinancialCalculator.calculateAccountBalance(savedAccount, txsAfterRestart)
            assertEquals(67_050L, balance.netBalancePaise)

            val auditLogs = repoLaunch2.observeAuditLogsForAccount(createdAccountId).first()
            assertEquals(2, auditLogs.size)

            val syncQueue = repoLaunch2.observeSyncQueue().first()
            assertEquals(3, syncQueue.size) // 1 account + 2 transactions
            assertTrue(syncQueue.all { it.status == SyncStatus.PENDING })
        } finally {
            connLaunch2.close()
        }
    }

    @Test
    fun `demo seeding is strictly blocked in production builds and never modifies non-empty ledgers`() = runBlocking {
        val dbFile = File(tempFolder.newFolder("seed_guards"), "simpbook_guards.db")
        val conn = openFreshRoomV2Database(dbFile)
        try {
            val repository = LedgerRepositoryImpl(
                dao = PersistentTestDao(conn),
                clock = { baseEpochMs }
            )

            // Guard 1: Production build (isDebugBuild = false) must fail and leave DB empty
            val prodAttempt = repository.seedDevelopmentDemoData(isDebugBuild = false)
            assertTrue(prodAttempt.isFailure)
            assertTrue(repository.observeAllAccounts().first().isEmpty())
            assertTrue(repository.observeAllTransactions().first().isEmpty())
            assertTrue(repository.observeSyncQueue().first().isEmpty())

            // Create one real merchant account
            val realAccount = repository.createAccount(
                name = "Real Merchant Customer",
                phoneNumber = "9000011111",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 50_000L,
                villageOrNotes = "Real Shop"
            ).getOrThrow()

            // Guard 2: Even in a debug build, manual demo seeding MUST NOT touch a non-empty ledger
            val nonEmptyAttempt = repository.seedDevelopmentDemoData(isDebugBuild = true)
            assertTrue(nonEmptyAttempt.isFailure)
            val remainingAccounts = repository.observeAllAccounts().first()
            assertEquals(1, remainingAccounts.size)
            assertEquals(realAccount.id, remainingAccounts.single().id)
            assertEquals("Real Merchant Customer", remainingAccounts.single().name)
        } finally {
            conn.close()
        }
    }

    @Test
    fun `explicit debug-only manual demo seeding works only on empty debug ledger with PENDING sync status`() = runBlocking {
        val dbFile = File(tempFolder.newFolder("dev_manual_seed"), "simpbook_dev_seed.db")
        val conn = openFreshRoomV2Database(dbFile)
        try {
            val repository = LedgerRepositoryImpl(
                dao = PersistentTestDao(conn),
                clock = { baseEpochMs }
            )

            val seededAccountsCount = repository.seedDevelopmentDemoData(isDebugBuild = true).getOrThrow()
            assertEquals(4, seededAccountsCount)
            assertEquals(4, repository.observeAllAccounts().first().size)
            assertEquals(6, repository.observeAllTransactions().first().size)
            // Every manually seeded dev record must still respect truthful PENDING sync status
            assertTrue(repository.observeAllAccounts().first().all { it.syncStatus == SyncStatus.PENDING })
            assertTrue(repository.observeAllTransactions().first().all { it.syncStatus == SyncStatus.PENDING })
            assertTrue(repository.observeSyncQueue().first().all { it.status == SyncStatus.PENDING })

            // Calling a second time is rejected so existing records are never duplicated or reset
            assertTrue(repository.seedDevelopmentDemoData(isDebugBuild = true).isFailure)
            assertEquals(4, repository.observeAllAccounts().first().size)
        } finally {
            conn.close()
        }
    }

    private fun openFreshRoomV2Database(dbFile: File): SQLiteConnection {
        val conn = BundledSQLiteDriver().open(dbFile.absolutePath)
        val impl = SimpbookDatabase_Impl()
        val method = SimpbookDatabase_Impl::class.java.getDeclaredMethod("createOpenDelegate")
        method.isAccessible = true
        val delegate = method.invoke(impl) as RoomOpenDelegate
        delegate.createAllTables(conn)
        return conn
    }

    private fun queryCount(conn: SQLiteConnection, tableName: String): Long {
        return conn.prepare("SELECT COUNT(*) FROM `$tableName`").use { stmt ->
            if (stmt.step()) stmt.getLong(0) else 0L
        }
    }

    private class PersistentTestDao(
        private val conn: SQLiteConnection
    ) : SimpbookDao {
        private val tick = MutableStateFlow(0L)
        private fun touch() { tick.value += 1L }

        private fun <T> inTx(block: () -> T): T {
            conn.execSQL("BEGIN IMMEDIATE")
            return try {
                val res = block()
                conn.execSQL("COMMIT")
                touch()
                res
            } catch (t: Throwable) {
                try { conn.execSQL("ROLLBACK") } catch (_: Throwable) {}
                throw t
            }
        }

        override fun observeAllAccounts(): Flow<List<AccountEntity>> = tick.map { readAccounts() }
        override suspend fun getAllAccountsList(): List<AccountEntity> = readAccounts()
        override suspend fun getAccountById(accountId: String): AccountEntity? =
            conn.prepare("SELECT * FROM ledger_accounts WHERE id = ? LIMIT 1").use { s ->
                s.bindText(1, accountId)
                if (s.step()) readAccount(s) else null
            }

        override suspend fun getMaxPageNumber(): Int =
            conn.prepare("SELECT COALESCE(MAX(pageNumber), 0) FROM ledger_accounts").use { s ->
                if (s.step()) s.getLong(0).toInt() else 0
            }

        override suspend fun insertAccount(account: AccountEntity) { insertAccountRaw(account); touch() }
        override suspend fun updateAccountTimestamp(accountId: String, updatedAt: Long, syncStatus: String) {
            conn.prepare("UPDATE ledger_accounts SET updatedAtEpochMs = ?, syncStatus = ? WHERE id = ?").use { s ->
                s.bindLong(1, updatedAt); s.bindText(2, syncStatus); s.bindText(3, accountId); s.step()
            }
            touch()
        }
        override suspend fun updateAccountTimestampOnly(accountId: String, updatedAt: Long) {
            updateAccountTsOnlyRaw(accountId, updatedAt); touch()
        }

        override fun observeTransactionsForAccount(accountId: String): Flow<List<TransactionEntity>> =
            tick.map { readTxsForAccount(accountId) }
        override fun observeAllTransactions(): Flow<List<TransactionEntity>> = tick.map { readAllTxs() }
        override suspend fun getTransactionById(transactionId: String): TransactionEntity? =
            conn.prepare("SELECT * FROM ledger_transactions WHERE id = ? LIMIT 1").use { s ->
                s.bindText(1, transactionId)
                if (s.step()) readTx(s) else null
            }
        override suspend fun getTransactionByIdempotencyKey(idempotencyKey: String): TransactionEntity? =
            conn.prepare("SELECT * FROM ledger_transactions WHERE idempotencyKey = ? LIMIT 1").use { s ->
                s.bindText(1, idempotencyKey)
                if (s.step()) readTx(s) else null
            }
        override suspend fun insertTransaction(transaction: TransactionEntity) { insertTxRaw(transaction); touch() }
        override suspend fun markTransactionReversed(transactionId: String, syncStatus: String) {
            markTxReversedRaw(transactionId, syncStatus); touch()
        }

        override fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntity>> =
            tick.map { readAuditLogs(accountId) }
        override suspend fun getAuditLogForTransaction(transactionId: String): AuditLogEntity? =
            conn.prepare("SELECT * FROM audit_logs WHERE transactionId = ? ORDER BY timestampEpochMs ASC LIMIT 1").use { s ->
                s.bindText(1, transactionId)
                if (s.step()) {
                    AuditLogEntity(
                        id = s.getText(0),
                        accountId = s.getText(1),
                        transactionId = s.getText(2),
                        actionType = s.getText(3),
                        summary = s.getText(4),
                        previousAmountPaise = if (s.isNull(5)) null else s.getLong(5),
                        newAmountPaise = s.getLong(6),
                        timestampEpochMs = s.getLong(7)
                    )
                } else null
            }
        override suspend fun insertAuditLog(auditLog: AuditLogEntity) { insertAuditRaw(auditLog); touch() }

        override fun observeSyncQueue(): Flow<List<SyncQueueEntity>> = tick.map { readAllSync() }
        override suspend fun getPendingSyncQueue(): List<SyncQueueEntity> =
            readAllSync().filter { it.status == "PENDING" || it.status == "FAILED" }.sortedBy { it.createdAtEpochMs }
        override suspend fun insertSyncQueueEntry(entry: SyncQueueEntity) { insertSyncRaw(entry); touch() }
        override suspend fun updateSyncQueuePayload(id: String, payloadJson: String) {
            conn.prepare("UPDATE sync_queue SET payloadJson = ? WHERE id = ?").use { s ->
                s.bindText(1, payloadJson); s.bindText(2, id); s.step()
            }
            touch()
        }
        override suspend fun updateSyncQueueStatus(id: String, status: String, retryCount: Int, lastAttempt: Long) {
            conn.prepare("UPDATE sync_queue SET status = ?, retryCount = ?, lastAttemptEpochMs = ? WHERE id = ?").use { s ->
                s.bindText(1, status); s.bindLong(2, retryCount.toLong()); s.bindLong(3, lastAttempt); s.bindText(4, id); s.step()
            }
            touch()
        }
        override suspend fun updateSyncQueueOutcome(
            id: String,
            status: String,
            retryCount: Int,
            lastAttempt: Long,
            lastError: String?,
            serverReceiptId: String?
        ) {
            conn.prepare(
                "UPDATE sync_queue SET status = ?, retryCount = ?, lastAttemptEpochMs = ?, lastError = ?, serverReceiptId = COALESCE(?, serverReceiptId) WHERE id = ?"
            ).use { s ->
                s.bindText(1, status)
                s.bindLong(2, retryCount.toLong())
                s.bindLong(3, lastAttempt)
                if (lastError == null) s.bindNull(4) else s.bindText(4, lastError)
                if (serverReceiptId == null) s.bindNull(5) else s.bindText(5, serverReceiptId)
                s.bindText(6, id)
                s.step()
            }
            touch()
        }
        override suspend fun updateAccountSyncStatus(entityId: String, syncStatus: String) {
            conn.prepare("UPDATE ledger_accounts SET syncStatus = ? WHERE id = ?").use { s ->
                s.bindText(1, syncStatus); s.bindText(2, entityId); s.step()
            }
            touch()
        }
        override suspend fun updateTransactionSyncStatus(entityId: String, syncStatus: String) {
            conn.prepare("UPDATE ledger_transactions SET syncStatus = ? WHERE id = ?").use { s ->
                s.bindText(1, syncStatus); s.bindText(2, entityId); s.step()
            }
            touch()
        }
        override suspend fun markAccountSynced(entityId: String) = updateAccountSyncStatus(entityId, "SYNCED")
        override suspend fun markTransactionSynced(entityId: String) = updateTransactionSyncStatus(entityId, "SYNCED")
        override suspend fun getSyncMetadata(): com.example.core.data.local.SyncMetadataEntity? = null
        override suspend fun insertSyncMetadataIfAbsent(metadata: com.example.core.data.local.SyncMetadataEntity) {}
        override suspend fun bindFirstMerchantOnce(merchantId: String, accountStatus: String, verifiedEpochMs: Long): Int = 0
        override suspend fun updateVerifiedMerchantStatus(accountStatus: String, verifiedEpochMs: Long) {}
        override suspend fun updateSyncBlockedReason(reason: String?) {}

        override suspend fun createAccountTransactional(account: AccountEntity, syncEntry: SyncQueueEntity) {
            inTx { insertAccountRaw(account); insertSyncRaw(syncEntry) }
        }

        override suspend fun insertConfirmedTransactionTransactional(
            transaction: TransactionEntity,
            auditLog: AuditLogEntity,
            syncEntry: SyncQueueEntity
        ) {
            inTx {
                val exists = conn.prepare("SELECT id FROM ledger_transactions WHERE idempotencyKey = ? LIMIT 1").use { s ->
                    s.bindText(1, transaction.idempotencyKey); s.step()
                }
                if (exists) return@inTx
                insertTxRaw(transaction)
                insertAuditRaw(auditLog)
                insertSyncRaw(syncEntry)
                updateAccountTsOnlyRaw(transaction.accountId, transaction.createdAtEpochMs)
            }
        }

        override suspend fun correctTransactionTransactional(
            originalTransactionId: String,
            correctionTransaction: TransactionEntity,
            auditLog: AuditLogEntity,
            syncEntry: SyncQueueEntity
        ) {
            inTx {
                markTxReversedRaw(originalTransactionId, "PENDING")
                insertTxRaw(correctionTransaction)
                insertAuditRaw(auditLog)
                insertSyncRaw(syncEntry)
                updateAccountTsOnlyRaw(correctionTransaction.accountId, correctionTransaction.createdAtEpochMs)
            }
        }

        private fun insertAccountRaw(a: AccountEntity) {
            conn.prepare(
                "INSERT INTO ledger_accounts (id,pageNumber,name,phoneNumber,accountType,openingBalancePaise,villageOrNotes,createdAtEpochMs,updatedAtEpochMs,syncStatus,idempotencyKey) VALUES (?,?,?,?,?,?,?,?,?,?,?)"
            ).use { s ->
                s.bindText(1, a.id); s.bindLong(2, a.pageNumber.toLong()); s.bindText(3, a.name)
                s.bindText(4, a.phoneNumber); s.bindText(5, a.accountType); s.bindLong(6, a.openingBalancePaise)
                s.bindText(7, a.villageOrNotes); s.bindLong(8, a.createdAtEpochMs); s.bindLong(9, a.updatedAtEpochMs)
                s.bindText(10, a.syncStatus); s.bindText(11, a.idempotencyKey); s.step()
            }
        }

        private fun insertTxRaw(t: TransactionEntity) {
            conn.prepare(
                "INSERT INTO ledger_transactions (id,idempotencyKey,accountId,type,amountPaise,itemDescription,transactionDateEpochMs,createdAtEpochMs,isBackdated,correctsTransactionId,correctionReason,isReversedByCorrection,voiceTranscript,syncStatus) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
            ).use { s ->
                s.bindText(1, t.id); s.bindText(2, t.idempotencyKey); s.bindText(3, t.accountId)
                s.bindText(4, t.type); s.bindLong(5, t.amountPaise); s.bindText(6, t.itemDescription)
                s.bindLong(7, t.transactionDateEpochMs); s.bindLong(8, t.createdAtEpochMs)
                s.bindLong(9, if (t.isBackdated) 1L else 0L)
                if (t.correctsTransactionId == null) s.bindNull(10) else s.bindText(10, t.correctsTransactionId)
                if (t.correctionReason == null) s.bindNull(11) else s.bindText(11, t.correctionReason)
                s.bindLong(12, if (t.isReversedByCorrection) 1L else 0L)
                if (t.voiceTranscript == null) s.bindNull(13) else s.bindText(13, t.voiceTranscript)
                s.bindText(14, t.syncStatus); s.step()
            }
        }

        private fun insertAuditRaw(l: AuditLogEntity) {
            conn.prepare(
                "INSERT OR REPLACE INTO audit_logs (id,accountId,transactionId,actionType,summary,previousAmountPaise,newAmountPaise,timestampEpochMs) VALUES (?,?,?,?,?,?,?,?)"
            ).use { s ->
                s.bindText(1, l.id); s.bindText(2, l.accountId); s.bindText(3, l.transactionId)
                s.bindText(4, l.actionType); s.bindText(5, l.summary)
                if (l.previousAmountPaise == null) s.bindNull(6) else s.bindLong(6, l.previousAmountPaise)
                s.bindLong(7, l.newAmountPaise); s.bindLong(8, l.timestampEpochMs); s.step()
            }
        }

        private fun insertSyncRaw(e: SyncQueueEntity) {
            conn.prepare(
                "INSERT OR IGNORE INTO sync_queue (id,entityType,entityId,idempotencyKey,payloadJson,status,retryCount,lastAttemptEpochMs,createdAtEpochMs,lastError,serverReceiptId) VALUES (?,?,?,?,?,?,?,?,?,?,?)"
            ).use { s ->
                s.bindText(1, e.id); s.bindText(2, e.entityType); s.bindText(3, e.entityId)
                s.bindText(4, e.idempotencyKey); s.bindText(5, e.payloadJson); s.bindText(6, e.status)
                s.bindLong(7, e.retryCount.toLong())
                if (e.lastAttemptEpochMs == null) s.bindNull(8) else s.bindLong(8, e.lastAttemptEpochMs)
                s.bindLong(9, e.createdAtEpochMs)
                if (e.lastError == null) s.bindNull(10) else s.bindText(10, e.lastError)
                if (e.serverReceiptId == null) s.bindNull(11) else s.bindText(11, e.serverReceiptId)
                s.step()
            }
        }

        private fun updateAccountTsOnlyRaw(accountId: String, updatedAt: Long) {
            conn.prepare("UPDATE ledger_accounts SET updatedAtEpochMs = ? WHERE id = ?").use { s ->
                s.bindLong(1, updatedAt); s.bindText(2, accountId); s.step()
            }
        }

        private fun markTxReversedRaw(txId: String, syncStatus: String) {
            conn.prepare("UPDATE ledger_transactions SET isReversedByCorrection = 1, syncStatus = ? WHERE id = ?").use { s ->
                s.bindText(1, syncStatus); s.bindText(2, txId); s.step()
            }
        }

        private fun readAccounts(): List<AccountEntity> = buildList {
            conn.prepare("SELECT * FROM ledger_accounts ORDER BY pageNumber ASC").use { s ->
                while (s.step()) add(readAccount(s))
            }
        }

        private fun readTxsForAccount(accountId: String): List<TransactionEntity> = buildList {
            conn.prepare("SELECT * FROM ledger_transactions WHERE accountId = ? ORDER BY transactionDateEpochMs ASC, createdAtEpochMs ASC").use { s ->
                s.bindText(1, accountId)
                while (s.step()) add(readTx(s))
            }
        }

        private fun readAllTxs(): List<TransactionEntity> = buildList {
            conn.prepare("SELECT * FROM ledger_transactions ORDER BY transactionDateEpochMs ASC, createdAtEpochMs ASC").use { s ->
                while (s.step()) add(readTx(s))
            }
        }

        private fun readAuditLogs(accountId: String): List<AuditLogEntity> = buildList {
            conn.prepare("SELECT * FROM audit_logs WHERE accountId = ? ORDER BY timestampEpochMs DESC").use { s ->
                s.bindText(1, accountId)
                while (s.step()) {
                    add(
                        AuditLogEntity(
                            id = s.getText(0),
                            accountId = s.getText(1),
                            transactionId = s.getText(2),
                            actionType = s.getText(3),
                            summary = s.getText(4),
                            previousAmountPaise = if (s.isNull(5)) null else s.getLong(5),
                            newAmountPaise = s.getLong(6),
                            timestampEpochMs = s.getLong(7)
                        )
                    )
                }
            }
        }

        private fun readAllSync(): List<SyncQueueEntity> = buildList {
            conn.prepare("SELECT * FROM sync_queue ORDER BY createdAtEpochMs DESC").use { s ->
                while (s.step()) {
                    add(
                        SyncQueueEntity(
                            id = s.getText(0),
                            entityType = s.getText(1),
                            entityId = s.getText(2),
                            idempotencyKey = s.getText(3),
                            payloadJson = s.getText(4),
                            status = s.getText(5),
                            retryCount = s.getLong(6).toInt(),
                            lastAttemptEpochMs = if (s.isNull(7)) null else s.getLong(7),
                            createdAtEpochMs = s.getLong(8),
                            lastError = if (s.isNull(9)) null else s.getText(9),
                            serverReceiptId = if (s.isNull(10)) null else s.getText(10)
                        )
                    )
                }
            }
        }

        private fun readAccount(s: SQLiteStatement) = AccountEntity(
            id = s.getText(0), pageNumber = s.getLong(1).toInt(), name = s.getText(2),
            phoneNumber = s.getText(3), accountType = s.getText(4), openingBalancePaise = s.getLong(5),
            villageOrNotes = s.getText(6), createdAtEpochMs = s.getLong(7), updatedAtEpochMs = s.getLong(8),
            syncStatus = s.getText(9), idempotencyKey = s.getText(10)
        )

        private fun readTx(s: SQLiteStatement) = TransactionEntity(
            id = s.getText(0), idempotencyKey = s.getText(1), accountId = s.getText(2),
            type = s.getText(3), amountPaise = s.getLong(4), itemDescription = s.getText(5),
            transactionDateEpochMs = s.getLong(6), createdAtEpochMs = s.getLong(7),
            isBackdated = s.getLong(8) != 0L,
            correctsTransactionId = if (s.isNull(9)) null else s.getText(9),
            correctionReason = if (s.isNull(10)) null else s.getText(10),
            isReversedByCorrection = s.getLong(11) != 0L,
            voiceTranscript = if (s.isNull(12)) null else s.getText(12),
            syncStatus = s.getText(13)
        )
    }
}
