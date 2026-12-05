package com.example

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.room.RoomOpenDelegate
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.example.core.data.local.AccountEntity
import com.example.core.data.local.AuditLogEntity
import com.example.core.data.local.SimpbookDao
import com.example.core.data.local.SimpbookDatabase_Impl
import com.example.core.data.local.SyncMetadataEntity
import com.example.core.data.local.SyncQueueEntity
import com.example.core.data.local.TransactionEntity
import com.example.core.data.security.EncryptedCloudSessionStore
import com.example.core.data.security.EncryptedPayload
import com.example.core.data.security.SecretBoxCipher
import com.example.core.data.sync.CloudAuthManager
import com.example.core.data.sync.RoomSyncMetadataStore
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthException
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthProvider
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionReadResult
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.MerchantBootstrapProvider
import com.shivapeddi.simpbook.core.domain.sync.MerchantOwnershipState
import com.shivapeddi.simpbook.core.domain.sync.VerifiedMerchantProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Security & integration test suite for Phase 3B-1:
 * - Real JCA AES-256-GCM authenticated encryption + real on-disk Preferences DataStore
 * - Tampered ciphertext / IV / corrupted envelope fail-closed wipe & recovery
 * - Real SQLite v3 Room `sync_metadata` persistence & write-once merchant binding
 * - Explicit user confirmation required for first-time merchant binding (no auto-bind)
 * - Merchant identity mismatch blocks sync with zero local ledger mutation
 * - Single-flight mutex token refresh under concurrency
 * - Secure sign-out preserving `linkedMerchantId` and offline ledger data
 * - Android Auto Backup & Data Extraction XML exclusions
 *
 * Environment note: Hardware `AndroidKeyStore` TEE key storage is device/emulator-only and
 * cannot execute on a headless Linux JVM; this suite exercises real JCA `AES/GCM/NoPadding`
 * (256-bit key, 12-byte randomized IV, 128-bit GCM auth tag) via the exact [SecretBoxCipher]
 * boundary used by [EncryptedCloudSessionStore].
 */
class CloudSessionAndAuthManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var sessionFile: File
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var aesGcmCipher: JcaAes256GcmSecretBox
    private lateinit var sessionStore: EncryptedCloudSessionStore
    private lateinit var sqliteConn: SQLiteConnection
    private lateinit var metadataDao: SqliteSyncMetadataDao
    private lateinit var metadataStore: RoomSyncMetadataStore
    private var nowEpochMs = 1_765_000_000_000L

    @Before
    fun setUp() {
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dsDir = tempFolder.newFolder("cloud_session_ds")
        sessionFile = File(dsDir, "${EncryptedCloudSessionStore.DATASTORE_NAME}.preferences_pb")
        dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { sessionFile }
        )
        aesGcmCipher = JcaAes256GcmSecretBox()
        sessionStore = EncryptedCloudSessionStore(dataStore = dataStore, secretBox = aesGcmCipher)

        val dbFile = File(tempFolder.newFolder("auth_meta_db"), "simpbook_auth_test.db")
        sqliteConn = BundledSQLiteDriver().open(dbFile.absolutePath)
        val impl = SimpbookDatabase_Impl()
        val method = SimpbookDatabase_Impl::class.java.getDeclaredMethod("createOpenDelegate")
        method.isAccessible = true
        (method.invoke(impl) as RoomOpenDelegate).createAllTables(sqliteConn)
        metadataDao = SqliteSyncMetadataDao(sqliteConn)
        metadataStore = RoomSyncMetadataStore(metadataDao)
    }

    @After
    fun tearDown() {
        sqliteConn.close()
        dataStoreScope.cancel()
    }

    @Test
    fun `aes256 gcm encrypted session round-trips cleanly, rotates IV per write, and never writes plaintext tokens on disk`() = runBlocking {
        assertEquals(CloudSessionReadResult.Empty, sessionStore.readSession())

        val session = CloudAuthSession(
            accessToken = "eyJhbGciOiJIUzI1NiJ9.SENSITIVE_ACCESS_TOKEN_PAYLOAD.sig1",
            refreshToken = "SENSITIVE_REFRESH_TOKEN_VALUE_987654",
            userId = "merchant-uuid-1111",
            email = "owner@kiranashop.example",
            expiresAtEpochMs = nowEpochMs + 3_600_000L
        )

        sessionStore.saveSession(session)

        // Verify disk file bytes do NOT contain plaintext tokens or email
        val rawDiskBytes = sessionFile.readBytes().decodeToString()
        assertFalse(rawDiskBytes.contains("SENSITIVE_ACCESS_TOKEN_PAYLOAD"))
        assertFalse(rawDiskBytes.contains("SENSITIVE_REFRESH_TOKEN_VALUE_987654"))
        assertFalse(rawDiskBytes.contains("owner@kiranashop.example"))

        val prefs1 = dataStore.data.first()
        val iv1 = prefs1[EncryptedCloudSessionStore.KEY_SESSION_IV]!!
        val ct1 = prefs1[EncryptedCloudSessionStore.KEY_SESSION_CIPHERTEXT]!!

        // Saving the same session again MUST generate a fresh random 12-byte GCM IV & distinct ciphertext
        sessionStore.saveSession(session)
        val prefs2 = dataStore.data.first()
        val iv2 = prefs2[EncryptedCloudSessionStore.KEY_SESSION_IV]!!
        val ct2 = prefs2[EncryptedCloudSessionStore.KEY_SESSION_CIPHERTEXT]!!
        assertNotEquals(iv1, iv2)
        assertNotEquals(ct1, ct2)

        val read = sessionStore.readSession()
        assertTrue(read is CloudSessionReadResult.Present)
        assertEquals(session, (read as CloudSessionReadResult.Present).session)
    }

    @Test
    fun `tampered ciphertext or corrupted IV fails closed, clears session store, leaves Room ledger untouched, and recovers cleanly`() = runBlocking {
        // Seed a local ledger account in SQLite to prove session corruption NEVER touches Room data
        seedLocalAccount("acc_existing_1", "Ravi Kumar", 25_000L)

        val session = CloudAuthSession(
            accessToken = "jwt_original_access",
            refreshToken = "rt_original_refresh",
            userId = "merchant-uuid-1111",
            email = "owner@kiranashop.example",
            expiresAtEpochMs = nowEpochMs + 3_600_000L
        )
        sessionStore.saveSession(session)

        // Tamper 1 bit in the stored AES-GCM ciphertext to trigger AEADBadTagException
        val storedCiphertextB64 = dataStore.data.first()[EncryptedCloudSessionStore.KEY_SESSION_CIPHERTEXT]!!
        val rawCt = EncryptedCloudSessionStore.decodeBase64Strict(storedCiphertextB64)!!
        rawCt[rawCt.lastIndex] = (rawCt[rawCt.lastIndex].toInt() xor 0x01).toByte()
        dataStore.edit { prefs ->
            prefs[EncryptedCloudSessionStore.KEY_SESSION_CIPHERTEXT] =
                EncryptedCloudSessionStore.encodeBase64(rawCt)
        }

        val authManager = CloudAuthManager(
            sessionStore = sessionStore,
            authProvider = FakeAuthProvider(),
            bootstrapProvider = FakeBootstrapProvider(),
            syncMetadataStore = metadataStore,
            clockEpochMs = { nowEpochMs }
        )

        val restored = authManager.restoreSession()
        assertTrue(
            "Tampered ciphertext must fail closed with CorruptedCleared",
            restored is CloudSessionReadResult.CorruptedCleared
        )
        assertEquals(MerchantOwnershipState.Unauthenticated, authManager.ownershipState.value)
        assertFalse(authManager.ownershipState.value.isSyncAllowed)

        // Subsequent read MUST be clean Empty (corrupted material wiped)
        assertEquals(CloudSessionReadResult.Empty, sessionStore.readSession())

        // Local Room ledger account MUST be completely untouched
        assertEquals(1, countRows("ledger_accounts"))

        // Also test corrupted non-Base64 IV
        dataStore.edit { prefs ->
            prefs[EncryptedCloudSessionStore.KEY_SESSION_SCHEMA] = 1
            prefs[EncryptedCloudSessionStore.KEY_SESSION_IV] = "!!!not-valid-base64!!!"
            prefs[EncryptedCloudSessionStore.KEY_SESSION_CIPHERTEXT] = "AAAA"
        }
        assertTrue(sessionStore.readSession() is CloudSessionReadResult.CorruptedCleared)
        assertEquals(CloudSessionReadResult.Empty, sessionStore.readSession())

        // Clean recovery: saving a fresh session works immediately after corruption wipe
        sessionStore.saveSession(session.copy(accessToken = "jwt_recovered"))
        val recovered = sessionStore.readSession() as CloudSessionReadResult.Present
        assertEquals("jwt_recovered", recovered.session.accessToken)
    }

    @Test
    fun `first-time binding requires explicit user confirmation and merchant mismatch blocks sync with zero local ledger mutation`() = runBlocking {
        seedLocalAccount("acc_kirana_1", "Sita Devi", 40_000L)

        val merchantAId = "merchant-aaaa-1111"
        val merchantBId = "merchant-bbbb-2222"

        val fakeAuth = FakeAuthProvider(
            nextSession = CloudAuthSession(
                accessToken = "jwt_a_1",
                refreshToken = "rt_a_1",
                userId = merchantAId,
                email = "merchantA@example.com",
                expiresAtEpochMs = nowEpochMs + 3_600_000L
            )
        )
        val fakeBootstrap = FakeBootstrapProvider(
            nextProfile = VerifiedMerchantProfile(
                merchantId = merchantAId,
                shopName = "Sri Lakshmi Kirana",
                preferredLanguage = "en",
                accountStatus = MerchantAccountStatus.ACTIVE,
                lastSyncSeq = 0L
            )
        )
        val manager = CloudAuthManager(
            sessionStore = sessionStore,
            authProvider = fakeAuth,
            bootstrapProvider = fakeBootstrap,
            syncMetadataStore = metadataStore,
            clockEpochMs = { nowEpochMs }
        )

        // 1. Verify OTP + bootstrap on unlinked ledger MUST NOT auto-bind
        val firstState = manager.verifyEmailOtpAndBootstrap(
            email = "merchantA@example.com",
            otpCode = "123456",
            shopName = "Sri Lakshmi Kirana",
            preferredLanguage = "en"
        ).getOrThrow()
        assertTrue(firstState is MerchantOwnershipState.RequiresFirstBindConfirmation)
        assertFalse(firstState.isSyncAllowed)
        assertNull(metadataStore.getSyncMetadata().linkedMerchantId)

        // 2. Reject confirmation when userConfirmed = false
        val deniedBind = manager.confirmFirstTimeLedgerBinding(userConfirmed = false)
        assertTrue(deniedBind.isFailure)
        assertEquals(
            CloudAuthError.FirstBindConfirmationRequired,
            (deniedBind.exceptionOrNull() as CloudAuthException).error
        )
        assertNull(metadataStore.getSyncMetadata().linkedMerchantId)

        // 3. Explicit userConfirmed = true binds write-once and enables VerifiedMatch
        val boundState = manager.confirmFirstTimeLedgerBinding(userConfirmed = true).getOrThrow()
        assertTrue(boundState is MerchantOwnershipState.VerifiedMatch)
        assertTrue(boundState.isSyncAllowed)
        assertEquals(merchantAId, metadataStore.getSyncMetadata().linkedMerchantId)

        // 4. Sign out cleanly: wipes encrypted session, preserves linkedMerchantId & offline ledger
        fakeAuth.throwOnSignOut = true // Offline sign-out must still wipe local encrypted tokens!
        manager.signOut().getOrThrow()
        assertEquals(MerchantOwnershipState.Unauthenticated, manager.ownershipState.value)
        assertEquals(CloudSessionReadResult.Empty, sessionStore.readSession())
        assertEquals(merchantAId, metadataStore.getSyncMetadata().linkedMerchantId)
        assertEquals(1, countRows("ledger_accounts"))

        // 5. Different user (merchantB) signs in on same device -> STRICT MerchantMismatch block!
        fakeAuth.nextSession = CloudAuthSession(
            accessToken = "jwt_b_1",
            refreshToken = "rt_b_1",
            userId = merchantBId,
            email = "merchantB@example.com",
            expiresAtEpochMs = nowEpochMs + 3_600_000L
        )
        fakeBootstrap.nextProfile = VerifiedMerchantProfile(
            merchantId = merchantBId,
            shopName = "Other Shop",
            preferredLanguage = "en",
            accountStatus = MerchantAccountStatus.ACTIVE,
            lastSyncSeq = 12L
        )

        val mismatchState = manager.verifyEmailOtpAndBootstrap(
            email = "merchantB@example.com",
            otpCode = "654321",
            shopName = "Other Shop",
            preferredLanguage = "en"
        ).getOrThrow()
        assertTrue(mismatchState is MerchantOwnershipState.MerchantMismatch)
        val mismatch = mismatchState as MerchantOwnershipState.MerchantMismatch
        assertEquals(merchantAId, mismatch.linkedMerchantId)
        assertEquals(merchantBId, mismatch.authenticatedMerchantId)
        assertFalse(mismatch.isSyncAllowed)

        // Verify SQLite metadata preserved merchantAId and recorded syncBlockedReason
        val metaAfterMismatch = metadataStore.getSyncMetadata()
        assertEquals(merchantAId, metaAfterMismatch.linkedMerchantId)
        assertEquals("MERCHANT_MISMATCH", metaAfterMismatch.syncBlockedReason)

        // Verify local ledger data was NEVER deleted, modified, or mixed
        assertEquals(1, countRows("ledger_accounts"))
        assertEquals("Sita Devi", readAccountName("acc_kirana_1"))

        // Verify SQL write-once guard rejects overwriting linkedMerchantId even if called directly
        var overwriteBlocked = false
        try {
            metadataStore.bindFirstMerchant(merchantBId, "ACTIVE", nowEpochMs)
        } catch (e: CloudAuthException) {
            overwriteBlocked = e.error is CloudAuthError.MerchantMismatch
        }
        assertTrue("SQL write-once guard must prevent overwriting linkedMerchantId", overwriteBlocked)
    }

    @Test
    fun `inactive merchant and bootstrap identity mismatch are strictly blocked from syncing`() = runBlocking {
        val fakeAuth = FakeAuthProvider(
            nextSession = CloudAuthSession(
                accessToken = "jwt_user_1",
                refreshToken = "rt_user_1",
                userId = "user-1",
                email = "user1@example.com",
                expiresAtEpochMs = nowEpochMs + 3_600_000L
            )
        )
        val fakeBootstrap = FakeBootstrapProvider(
            nextProfile = VerifiedMerchantProfile(
                merchantId = "different-merchant-id",
                shopName = "Spoofed",
                preferredLanguage = "en",
                accountStatus = MerchantAccountStatus.ACTIVE,
                lastSyncSeq = 0L
            )
        )
        val manager = CloudAuthManager(
            sessionStore = sessionStore,
            authProvider = fakeAuth,
            bootstrapProvider = fakeBootstrap,
            syncMetadataStore = metadataStore,
            clockEpochMs = { nowEpochMs }
        )

        // 1. Server profile merchantId != session.userId must fail closed
        val idMismatch = manager.verifyEmailOtpAndBootstrap("user1@example.com", "123456", "Shop", "en")
        assertTrue(idMismatch.isFailure)
        assertEquals(
            CloudAuthError.BootstrapIdentityMismatch,
            (idMismatch.exceptionOrNull() as CloudAuthException).error
        )
        assertFalse(manager.ownershipState.value.isSyncAllowed)

        // 2. PENDING_DELETION merchant cannot bind first time
        fakeBootstrap.nextProfile = VerifiedMerchantProfile(
            merchantId = "user-1",
            shopName = "Closing Shop",
            preferredLanguage = "en",
            accountStatus = MerchantAccountStatus.PENDING_DELETION,
            lastSyncSeq = 0L
        )
        val pendingDelState = manager.verifyEmailOtpAndBootstrap("user1@example.com", "123456", "Closing Shop", "en").getOrThrow()
        assertTrue(pendingDelState is MerchantOwnershipState.RequiresFirstBindConfirmation)
        assertFalse(pendingDelState.isSyncAllowed)

        val bindAttempt = manager.confirmFirstTimeLedgerBinding(userConfirmed = true)
        assertTrue(bindAttempt.isFailure)
        assertTrue((bindAttempt.exceptionOrNull() as CloudAuthException).error is CloudAuthError.MerchantNotActive)
        assertNull(metadataStore.getSyncMetadata().linkedMerchantId)
    }

    @Test
    fun `concurrent getValidAccessToken calls perform single-flight refresh with exactly one rotation request`() = runBlocking {
        val expiredSession = CloudAuthSession(
            accessToken = "jwt_expired",
            refreshToken = "rt_old_1",
            userId = "merchant-single-flight",
            email = "sf@example.com",
            expiresAtEpochMs = nowEpochMs - 5_000L // Already expired
        )
        sessionStore.saveSession(expiredSession)

        val fakeAuth = FakeAuthProvider(
            refreshDelayMs = 40L,
            refreshedSession = CloudAuthSession(
                accessToken = "jwt_fresh_rotated",
                refreshToken = "rt_new_2",
                userId = "merchant-single-flight",
                email = "sf@example.com",
                expiresAtEpochMs = nowEpochMs + 3_600_000L
            )
        )
        val manager = CloudAuthManager(
            sessionStore = sessionStore,
            authProvider = fakeAuth,
            bootstrapProvider = FakeBootstrapProvider(),
            syncMetadataStore = metadataStore,
            clockEpochMs = { nowEpochMs }
        )

        val tokens = (1..8).map {
            async(Dispatchers.Default) {
                manager.getValidAccessToken().getOrThrow()
            }
        }.awaitAll()

        assertEquals(1, fakeAuth.refreshCalls.get())
        assertTrue(tokens.all { it == "jwt_fresh_rotated" })

        val persisted = (sessionStore.readSession() as CloudSessionReadResult.Present).session
        assertEquals("jwt_fresh_rotated", persisted.accessToken)
        assertEquals("rt_new_2", persisted.refreshToken)
    }

    @Test
    fun `backup rules and data extraction rules exclude encrypted cloud session datastore`() {
        val backupRules = File("src/main/res/xml/backup_rules.xml").readText()
        val dataExtractionRules = File("src/main/res/xml/data_extraction_rules.xml").readText()
        val expectedPath = "datastore/${EncryptedCloudSessionStore.DATASTORE_NAME}.preferences_pb"

        assertTrue("backup_rules.xml must exclude $expectedPath", backupRules.contains(expectedPath))
        assertTrue("data_extraction_rules.xml must exclude $expectedPath", dataExtractionRules.contains(expectedPath))
    }

    private fun seedLocalAccount(id: String, name: String, openingBalancePaise: Long) {
        sqliteConn.prepare(
            "INSERT INTO ledger_accounts (id,pageNumber,name,phoneNumber,accountType,openingBalancePaise,villageOrNotes,createdAtEpochMs,updatedAtEpochMs,syncStatus,idempotencyKey) " +
                "VALUES (?, 1, ?, '9848000000', 'CUSTOMER', ?, 'Main Road', ?, ?, 'PENDING', ?)"
        ).use { stmt ->
            stmt.bindText(1, id)
            stmt.bindText(2, name)
            stmt.bindLong(3, openingBalancePaise)
            stmt.bindLong(4, nowEpochMs)
            stmt.bindLong(5, nowEpochMs)
            stmt.bindText(6, "acc_create_$id")
            stmt.step()
        }
    }

    private fun countRows(table: String): Int {
        return sqliteConn.prepare("SELECT COUNT(*) FROM `$table`").use { stmt ->
            if (stmt.step()) stmt.getLong(0).toInt() else 0
        }
    }

    private fun readAccountName(id: String): String? {
        return sqliteConn.prepare("SELECT name FROM ledger_accounts WHERE id = ?").use { stmt ->
            stmt.bindText(1, id)
            if (stmt.step()) stmt.getText(0) else null
        }
    }

    /**
     * Real JCA AES-256-GCM authenticated encryption implementation of [SecretBoxCipher]
     * using randomized 12-byte IVs and 128-bit GCM authentication tags.
     */
    private class JcaAes256GcmSecretBox : SecretBoxCipher {
        private val random = SecureRandom()
        private val secretKey: SecretKey = KeyGenerator.getInstance("AES").apply {
            init(256, random)
        }.generateKey()

        override fun encrypt(plaintext: ByteArray): EncryptedPayload {
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            val ciphertext = cipher.doFinal(plaintext)
            return EncryptedPayload(iv = iv, ciphertext = ciphertext)
        }

        override fun decrypt(payload: EncryptedPayload): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, payload.iv))
            return cipher.doFinal(payload.ciphertext)
        }
    }

    private class FakeAuthProvider(
        var nextSession: CloudAuthSession? = null,
        var refreshedSession: CloudAuthSession? = null,
        var refreshDelayMs: Long = 0L,
        var throwOnSignOut: Boolean = false
    ) : CloudAuthProvider {
        val refreshCalls = AtomicInteger(0)

        override suspend fun sendEmailOtp(email: String): Result<Unit> = Result.success(Unit)

        override suspend fun verifyEmailOtp(email: String, otpCode: String): Result<CloudAuthSession> {
            val session = nextSession ?: return Result.failure(
                CloudAuthException(CloudAuthError.InvalidOtp, "No session configured")
            )
            return Result.success(session)
        }

        override suspend fun refreshSession(refreshToken: String): Result<CloudAuthSession> {
            refreshCalls.incrementAndGet()
            if (refreshDelayMs > 0L) delay(refreshDelayMs)
            val rotated = refreshedSession ?: return Result.failure(
                CloudAuthException(CloudAuthError.SessionExpired, "Refresh expired")
            )
            return Result.success(rotated)
        }

        override suspend fun signOut(accessToken: String): Result<Unit> {
            if (throwOnSignOut) throw RuntimeException("Offline during remote logout")
            return Result.success(Unit)
        }
    }

    private class FakeBootstrapProvider(
        var nextProfile: VerifiedMerchantProfile? = null
    ) : MerchantBootstrapProvider {
        override suspend fun bootstrapMerchant(
            accessToken: String,
            shopName: String,
            preferredLanguage: String
        ): Result<VerifiedMerchantProfile> {
            val profile = nextProfile ?: return Result.failure(
                CloudAuthException(CloudAuthError.ServerError(500), "No profile configured")
            )
            return Result.success(profile)
        }
    }

    private class SqliteSyncMetadataDao(
        private val conn: SQLiteConnection
    ) : SimpbookDao {
        override suspend fun getSyncMetadata(): SyncMetadataEntity? {
            return conn.prepare(
                "SELECT id, linkedMerchantId, lastPullSyncSeq, lastPushEpochMs, lastPullEpochMs, lastVerifiedEpochMs, merchantAccountStatus, syncBlockedReason FROM sync_metadata WHERE id = 1 LIMIT 1"
            ).use { s ->
                if (!s.step()) return null
                SyncMetadataEntity(
                    id = s.getLong(0).toInt(),
                    linkedMerchantId = if (s.isNull(1)) null else s.getText(1),
                    lastPullSyncSeq = s.getLong(2),
                    lastPushEpochMs = if (s.isNull(3)) null else s.getLong(3),
                    lastPullEpochMs = if (s.isNull(4)) null else s.getLong(4),
                    lastVerifiedEpochMs = if (s.isNull(5)) null else s.getLong(5),
                    merchantAccountStatus = if (s.isNull(6)) null else s.getText(6),
                    syncBlockedReason = if (s.isNull(7)) null else s.getText(7)
                )
            }
        }

        override suspend fun insertSyncMetadataIfAbsent(metadata: SyncMetadataEntity) {
            conn.prepare(
                "INSERT OR IGNORE INTO sync_metadata (id, linkedMerchantId, lastPullSyncSeq, lastPushEpochMs, lastPullEpochMs, lastVerifiedEpochMs, merchantAccountStatus, syncBlockedReason) VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
            ).use { s ->
                s.bindLong(1, metadata.id.toLong())
                if (metadata.linkedMerchantId == null) s.bindNull(2) else s.bindText(2, metadata.linkedMerchantId)
                s.bindLong(3, metadata.lastPullSyncSeq)
                if (metadata.lastPushEpochMs == null) s.bindNull(4) else s.bindLong(4, metadata.lastPushEpochMs)
                if (metadata.lastPullEpochMs == null) s.bindNull(5) else s.bindLong(5, metadata.lastPullEpochMs)
                if (metadata.lastVerifiedEpochMs == null) s.bindNull(6) else s.bindLong(6, metadata.lastVerifiedEpochMs)
                if (metadata.merchantAccountStatus == null) s.bindNull(7) else s.bindText(7, metadata.merchantAccountStatus)
                if (metadata.syncBlockedReason == null) s.bindNull(8) else s.bindText(8, metadata.syncBlockedReason)
                s.step()
            }
        }

        override suspend fun bindFirstMerchantOnce(
            merchantId: String,
            accountStatus: String,
            verifiedEpochMs: Long
        ): Int {
            conn.prepare(
                "UPDATE sync_metadata SET linkedMerchantId = ?, merchantAccountStatus = ?, lastVerifiedEpochMs = ?, syncBlockedReason = NULL WHERE id = 1 AND linkedMerchantId IS NULL"
            ).use { s ->
                s.bindText(1, merchantId)
                s.bindText(2, accountStatus)
                s.bindLong(3, verifiedEpochMs)
                s.step()
            }
            return conn.prepare("SELECT changes()").use { s ->
                if (s.step()) s.getLong(0).toInt() else 0
            }
        }

        override suspend fun updateVerifiedMerchantStatus(accountStatus: String, verifiedEpochMs: Long) {
            conn.prepare(
                "UPDATE sync_metadata SET merchantAccountStatus = ?, lastVerifiedEpochMs = ?, syncBlockedReason = NULL WHERE id = 1"
            ).use { s ->
                s.bindText(1, accountStatus)
                s.bindLong(2, verifiedEpochMs)
                s.step()
            }
        }

        override suspend fun updateSyncBlockedReason(reason: String?) {
            conn.prepare("UPDATE sync_metadata SET syncBlockedReason = ? WHERE id = 1").use { s ->
                if (reason == null) s.bindNull(1) else s.bindText(1, reason)
                s.step()
            }
        }

        // Unused ledger DAO methods for metadata-only test harness
        override fun observeAllAccounts(): Flow<List<AccountEntity>> = emptyFlow()
        override suspend fun getAllAccountsList(): List<AccountEntity> = emptyList()
        override suspend fun getAccountById(accountId: String): AccountEntity? = null
        override suspend fun getMaxPageNumber(): Int = 0
        override suspend fun insertAccount(account: AccountEntity) {}
        override suspend fun updateAccountTimestamp(accountId: String, updatedAt: Long, syncStatus: String) {}
        override suspend fun updateAccountTimestampOnly(accountId: String, updatedAt: Long) {}
        override fun observeTransactionsForAccount(accountId: String): Flow<List<TransactionEntity>> = emptyFlow()
        override fun observeAllTransactions(): Flow<List<TransactionEntity>> = emptyFlow()
        override suspend fun getTransactionById(transactionId: String): TransactionEntity? = null
        override suspend fun getTransactionByIdempotencyKey(idempotencyKey: String): TransactionEntity? = null
        override suspend fun insertTransaction(transaction: TransactionEntity) {}
        override suspend fun markTransactionReversed(transactionId: String, syncStatus: String) {}
        override fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntity>> = emptyFlow()
        override suspend fun getAuditLogForTransaction(transactionId: String): AuditLogEntity? = null
        override suspend fun insertAuditLog(auditLog: AuditLogEntity) {}
        override fun observeSyncQueue(): Flow<List<SyncQueueEntity>> = emptyFlow()
        override suspend fun getPendingSyncQueue(): List<SyncQueueEntity> = emptyList()
        override suspend fun insertSyncQueueEntry(entry: SyncQueueEntity) {}
        override suspend fun updateSyncQueuePayload(id: String, payloadJson: String) {}
        override suspend fun updateSyncQueueStatus(id: String, status: String, retryCount: Int, lastAttempt: Long) {}
        override suspend fun updateSyncQueueOutcome(id: String, status: String, retryCount: Int, lastAttempt: Long, lastError: String?, serverReceiptId: String?) {}
        override suspend fun updateAccountSyncStatus(entityId: String, syncStatus: String) {}
        override suspend fun updateTransactionSyncStatus(entityId: String, syncStatus: String) {}
        override suspend fun markAccountSynced(entityId: String) {}
        override suspend fun markTransactionSynced(entityId: String) {}
    }
}
