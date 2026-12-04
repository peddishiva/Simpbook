package com.example

import com.example.core.data.security.EncryptedPayload
import com.example.core.data.security.Pbkdf2PinKeyDerivation
import com.example.core.data.security.SecretBoxCipher
import com.shivapeddi.simpbook.core.domain.security.PinAuthenticator
import com.shivapeddi.simpbook.core.domain.security.PinCredentialRecord
import com.shivapeddi.simpbook.core.domain.security.PinCredentialStore
import com.shivapeddi.simpbook.core.domain.security.PinLockoutPolicy
import com.shivapeddi.simpbook.core.domain.security.PinLockoutState
import com.shivapeddi.simpbook.core.domain.security.PinSecuritySnapshot
import com.shivapeddi.simpbook.core.domain.security.PinVerificationResult
import com.shivapeddi.simpbook.core.domain.security.constantTimeEquals
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Security verification tests for Simpbook's hardened PIN authentication system:
 * - Fail-closed authentication bypass prevention
 * - PBKDF2-HMAC-SHA256 RFC test vectors and API 24-25 fallback equivalence
 * - Strict 4-ASCII-digit validation
 * - Persistent escalating retry throttling and lockout cooldown enforcement
 * - Controlled one-time upgrade of legacy salted SHA-256 installs
 * - Constant-time comparison and AES-256-GCM authenticated ciphertext tamper detection
 */
class PinSecurityTest {

    private class InMemoryPinStore(
        initialSnapshot: PinSecuritySnapshot = PinSecuritySnapshot(
            isPinEnabled = false,
            v2Record = null
        )
    ) : PinCredentialStore {
        var snapshot: PinSecuritySnapshot = initialSnapshot
        var throwOnRead: Boolean = false

        override suspend fun readSnapshot(): PinSecuritySnapshot {
            if (throwOnRead) throw IllegalStateException("Simulated store read error")
            return snapshot
        }

        override suspend fun saveV2CredentialAndClearLegacy(record: PinCredentialRecord) {
            snapshot = snapshot.copy(
                isPinEnabled = true,
                v2Record = record,
                v2RecordCorrupted = false,
                legacySha256Hash = null,
                legacySaltBase64 = null
            )
        }

        override suspend fun saveLockoutState(state: PinLockoutState) {
            snapshot = snapshot.copy(lockoutState = state)
        }

        override suspend fun clearAllPinCredentials() {
            snapshot = PinSecuritySnapshot(
                isPinEnabled = false,
                v2Record = null,
                v2RecordCorrupted = false,
                legacySha256Hash = null,
                legacySaltBase64 = null,
                lockoutState = PinLockoutState()
            )
        }
    }

    /**
     * Pure JVM AES-256-GCM [SecretBoxCipher] matching AndroidKeystoreSecretBox parameters
     * (AES-256, 12-byte random IV, 128-bit GCM auth tag).
     */
    private class JvmAesGcmSecretBox : SecretBoxCipher {
        private val random = SecureRandom()
        private val secretKey: SecretKey = KeyGenerator.getInstance("AES").apply {
            init(256, random)
        }.generateKey()

        override fun encrypt(plaintext: ByteArray): EncryptedPayload {
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            return EncryptedPayload(iv = iv, ciphertext = cipher.doFinal(plaintext))
        }

        override fun decrypt(payload: EncryptedPayload): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, payload.iv))
            return cipher.doFinal(payload.ciphertext)
        }
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString(separator = "") { b -> "%02x".format(b.toInt() and 0xFF) }

    // -------------------------------------------------------------------------
    // 1. Fail-closed auth bypass regression tests (CRITICAL)
    // -------------------------------------------------------------------------

    @Test
    fun `missing credentials when PIN enabled fails strictly closed and never unlocks`() = runTest {
        val store = InMemoryPinStore(
            PinSecuritySnapshot(
                isPinEnabled = true,
                v2Record = null,
                legacySha256Hash = null,
                legacySaltBase64 = null
            )
        )
        val auth = PinAuthenticator(
            store = store,
            keyDerivation = Pbkdf2PinKeyDerivation(),
            clockEpochMs = { 1_000_000L },
            iterations = 10_000
        )

        assertEquals(PinVerificationResult.CredentialUnavailable, auth.verifyPin("1234"))
        assertEquals(PinVerificationResult.CredentialUnavailable, auth.verifyPin("0000"))
    }

    @Test
    fun `disabled PIN with no credentials never returns Success on verifyPin`() = runTest {
        val store = InMemoryPinStore(
            PinSecuritySnapshot(
                isPinEnabled = false,
                v2Record = null
            )
        )
        val auth = PinAuthenticator(
            store = store,
            keyDerivation = Pbkdf2PinKeyDerivation(),
            clockEpochMs = { 1_000_000L },
            iterations = 10_000
        )

        assertEquals(PinVerificationResult.CredentialUnavailable, auth.verifyPin("1234"))
    }

    @Test
    fun `corrupted or undecryptable v2 credential fails closed even if legacy data exists`() = runTest {
        val kdf = Pbkdf2PinKeyDerivation()
        val legacySalt = kdf.encodeBase64(kdf.generateSalt())
        val legacyHash = kdf.computeLegacySha256Base64("2468", legacySalt)
        val store = InMemoryPinStore(
            PinSecuritySnapshot(
                isPinEnabled = true,
                v2Record = null,
                v2RecordCorrupted = true,
                legacySha256Hash = legacyHash,
                legacySaltBase64 = legacySalt
            )
        )
        val auth = PinAuthenticator(
            store = store,
            keyDerivation = kdf,
            clockEpochMs = { 1_000_000L },
            iterations = 10_000
        )

        assertEquals(PinVerificationResult.CredentialUnavailable, auth.verifyPin("2468"))
    }

    @Test
    fun `legacy hash without salt or store read exception fails strictly closed`() = runTest {
        val store = InMemoryPinStore(
            PinSecuritySnapshot(
                isPinEnabled = true,
                v2Record = null,
                legacySha256Hash = "someHashValue",
                legacySaltBase64 = "   "
            )
        )
        val auth = PinAuthenticator(
            store = store,
            keyDerivation = Pbkdf2PinKeyDerivation(),
            clockEpochMs = { 1_000_000L },
            iterations = 10_000
        )
        assertEquals(PinVerificationResult.CredentialUnavailable, auth.verifyPin("1234"))

        store.throwOnRead = true
        assertEquals(PinVerificationResult.CredentialUnavailable, auth.verifyPin("1234"))
    }

    // -------------------------------------------------------------------------
    // 2. PBKDF2-HMAC-SHA256 RFC vectors, API 24-25 fallback, and raw PIN safety
    // -------------------------------------------------------------------------

    @Test
    fun `PBKDF2-HMAC-SHA256 matches known test vectors and RFC 2898 fallback is bit-for-bit identical`() {
        val kdf = Pbkdf2PinKeyDerivation()
        val salt = "salt".toByteArray(Charsets.UTF_8)

        val dk1 = kdf.deriveKeyPbkdf2Sha256("password", salt, iterations = 1, keyLengthBytes = 32)
        assertEquals(
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            hex(dk1)
        )

        val dk2 = kdf.deriveKeyPbkdf2Sha256("password", salt, iterations = 2, keyLengthBytes = 32)
        assertEquals(
            "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
            hex(dk2)
        )

        val dk4096 = kdf.deriveKeyPbkdf2Sha256("password", salt, iterations = 4096, keyLengthBytes = 32)
        assertEquals(
            "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
            hex(dk4096)
        )

        // Verify pure HMAC-SHA256 fallback (used on Android API 24-25) matches JCA on 32 and 48 bytes
        val fallback32 = kdf.deriveKeyViaHmacSha256Rfc2898(
            passwordBytes = "password".toByteArray(Charsets.UTF_8),
            salt = salt,
            iterations = 4096,
            keyLengthBytes = 32
        )
        assertArrayEquals(dk4096, fallback32)

        val jca48 = kdf.deriveKeyPbkdf2Sha256("9876", salt, iterations = 250, keyLengthBytes = 48)
        val fallback48 = kdf.deriveKeyViaHmacSha256Rfc2898(
            passwordBytes = "9876".toByteArray(Charsets.UTF_8),
            salt = salt,
            iterations = 250,
            keyLengthBytes = 48
        )
        assertArrayEquals(jca48, fallback48)
    }

    @Test
    fun `configurePin produces unique random salts and never stores raw PIN`() = runTest {
        val store = InMemoryPinStore()
        val kdf = Pbkdf2PinKeyDerivation()
        val auth = PinAuthenticator(
            store = store,
            keyDerivation = kdf,
            clockEpochMs = { 1_000_000L },
            iterations = 10_000
        )

        assertTrue(auth.configurePin("4829").isSuccess)
        val firstRecord = store.snapshot.v2Record
        assertNotNull(firstRecord)
        assertFalse(firstRecord!!.encode().contains("4829"))
        assertEquals(PinLockoutPolicy.SALT_BYTES, kdf.decodeBase64(firstRecord.saltBase64)!!.size)
        assertEquals(
            PinLockoutPolicy.DERIVED_KEY_BYTES,
            kdf.decodeBase64(firstRecord.derivedHashBase64)!!.size
        )

        assertTrue(auth.configurePin("4829").isSuccess)
        val secondRecord = store.snapshot.v2Record!!
        assertNotEquals(firstRecord.saltBase64, secondRecord.saltBase64)
        assertNotEquals(firstRecord.derivedHashBase64, secondRecord.derivedHashBase64)

        assertEquals(PinVerificationResult.Success, auth.verifyPin("4829"))
    }

    // -------------------------------------------------------------------------
    // 3. Strict 4-ASCII-digit validation
    // -------------------------------------------------------------------------

    @Test
    fun `malformed PINs are rejected on configure and verify without burning lockout attempts`() = runTest {
        val store = InMemoryPinStore()
        val auth = PinAuthenticator(
            store = store,
            keyDerivation = Pbkdf2PinKeyDerivation(),
            clockEpochMs = { 1_000_000L },
            iterations = 10_000
        )

        val invalidInputs = listOf("", "123", "12345", "12a4", "12 4", "१२३४")
        for (bad in invalidInputs) {
            assertTrue("Expected failure for '$bad'", auth.configurePin(bad).isFailure)
        }

        assertTrue(auth.configurePin("1357").isSuccess)
        for (bad in invalidInputs) {
            assertEquals(PinVerificationResult.InvalidFormat, auth.verifyPin(bad))
        }
        assertEquals(0, store.snapshot.lockoutState.failedAttempts)
        assertEquals(PinVerificationResult.Success, auth.verifyPin("1357"))
    }

    // -------------------------------------------------------------------------
    // 4. Retry throttling, escalating lockouts, clock skew guard, and reset
    // -------------------------------------------------------------------------

    @Test
    fun `escalating lockout blocks even correct PIN during cooldown and resets on valid unlock`() = runTest {
        var nowMs = 1_700_000_000_000L
        val store = InMemoryPinStore()
        val auth = PinAuthenticator(
            store = store,
            keyDerivation = Pbkdf2PinKeyDerivation(),
            clockEpochMs = { nowMs },
            iterations = 10_000
        )

        assertTrue(auth.configurePin("7391").isSuccess)

        // Attempts 1..4 -> InvalidPin with countdown 4 -> 3 -> 2 -> 1
        for (attempt in 1..4) {
            val res = auth.verifyPin("0000")
            assertEquals(
                PinVerificationResult.InvalidPin(
                    failedAttempts = attempt,
                    remainingAttemptsBeforeLockout = 5 - attempt
                ),
                res
            )
        }

        // Attempt 5 -> 30-second lockout
        val lock30 = auth.verifyPin("0000") as PinVerificationResult.LockedOut
        assertEquals(30L, lock30.remainingSeconds)

        // Even the CORRECT PIN must be blocked during active lockout
        nowMs += 10_000L
        val stillLocked = auth.verifyPin("7391") as PinVerificationResult.LockedOut
        assertEquals(20L, stillLocked.remainingSeconds)

        // Advance past 30s -> Attempt 6 triggers 60s lockout
        nowMs += 20_000L
        val lock60 = auth.verifyPin("1111") as PinVerificationResult.LockedOut
        assertEquals(60L, lock60.remainingSeconds)

        // Advance past 60s -> Attempt 7 triggers 300s lockout
        nowMs += 60_000L
        val lock300 = auth.verifyPin("2222") as PinVerificationResult.LockedOut
        assertEquals(300L, lock300.remainingSeconds)

        // Advance past 300s -> Attempt 8 triggers 900s cap
        nowMs += 300_000L
        val lock900 = auth.verifyPin("3333") as PinVerificationResult.LockedOut
        assertEquals(900L, lock900.remainingSeconds)

        // Backward device clock jump cannot produce lockout > 900s
        nowMs -= 10_000_000L
        val clamped = auth.verifyPin("7391") as PinVerificationResult.LockedOut
        assertEquals(900L, clamped.remainingSeconds)

        // Move past the actual lockoutUntil timestamp and enter the correct PIN -> unlocks & resets
        nowMs = lock900.lockoutUntilEpochMs
        assertEquals(PinVerificationResult.Success, auth.verifyPin("7391"))
        assertEquals(0, store.snapshot.lockoutState.failedAttempts)
        assertEquals(0L, store.snapshot.lockoutState.lockoutUntilEpochMs)
    }

    // -------------------------------------------------------------------------
    // 5. Legacy v1 SHA-256 one-time upgrade path
    // -------------------------------------------------------------------------

    @Test
    fun `legacy salted SHA-256 upgrades to v2 PBKDF2 on valid unlock and enforces lockout on wrong PIN`() = runTest {
        val kdf = Pbkdf2PinKeyDerivation()
        val legacySalt = kdf.encodeBase64(kdf.generateSalt())
        val legacyHash = kdf.computeLegacySha256Base64("5678", legacySalt)
        val store = InMemoryPinStore(
            PinSecuritySnapshot(
                isPinEnabled = true,
                v2Record = null,
                legacySha256Hash = legacyHash,
                legacySaltBase64 = legacySalt
            )
        )
        val auth = PinAuthenticator(
            store = store,
            keyDerivation = kdf,
            clockEpochMs = { 1_000_000L },
            iterations = 10_000
        )

        // Wrong PIN does NOT upgrade and increments failure counter
        assertEquals(
            PinVerificationResult.InvalidPin(failedAttempts = 1, remainingAttemptsBeforeLockout = 4),
            auth.verifyPin("9999")
        )
        assertNull(store.snapshot.v2Record)
        assertNotNull(store.snapshot.legacySha256Hash)

        // Correct PIN unlocks, upgrades immediately to v2 PBKDF2, and clears legacy keys + failures
        assertEquals(PinVerificationResult.Success, auth.verifyPin("5678"))
        assertNotNull(store.snapshot.v2Record)
        assertNull(store.snapshot.legacySha256Hash)
        assertNull(store.snapshot.legacySaltBase64)
        assertEquals(0, store.snapshot.lockoutState.failedAttempts)

        // Subsequent verification runs cleanly against the upgraded v2 record
        assertEquals(PinVerificationResult.Success, auth.verifyPin("5678"))
    }

    // -------------------------------------------------------------------------
    // 6. Constant-time comparison, record serialization, and AES-GCM integrity
    // -------------------------------------------------------------------------

    @Test
    fun `constantTimeEquals and PinCredentialRecord decode validate edge cases strictly`() {
        assertTrue(constantTimeEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 3)))
        assertFalse(constantTimeEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 4)))
        assertFalse(constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 2, 3)))
        assertFalse(constantTimeEquals(byteArrayOf(), byteArrayOf()))

        val valid = PinCredentialRecord(
            version = PinLockoutPolicy.KDF_VERSION_PBKDF2_SHA256,
            iterations = 100_000,
            saltBase64 = "c2FsdA==",
            derivedHashBase64 = "aGFzaA=="
        )
        assertEquals(valid, PinCredentialRecord.decodeOrNull(valid.encode()))
        assertNull(PinCredentialRecord.decodeOrNull("1|100000|c2FsdA==|aGFzaA==")) // unsupported version
        assertNull(PinCredentialRecord.decodeOrNull("2|100|c2FsdA==|aGFzaA=="))    // iterations too low
        assertNull(PinCredentialRecord.decodeOrNull("2|100000||aGFzaA=="))         // empty salt
        assertNull(PinCredentialRecord.decodeOrNull("corrupted"))
    }

    @Test
    fun `AES-256-GCM envelope encrypts credential with unique IVs and rejects tampered ciphertext`() {
        val secretBox = JvmAesGcmSecretBox()
        val payload = "2|100000|c2FsdA==|aGFzaA==".encodeToByteArray()

        val enc1 = secretBox.encrypt(payload)
        val enc2 = secretBox.encrypt(payload)
        assertEquals(12, enc1.iv.size)
        assertFalse(enc1.iv.contentEquals(enc2.iv))
        assertArrayEquals(payload, secretBox.decrypt(enc1))
        assertArrayEquals(payload, secretBox.decrypt(enc2))

        // Flip 1 bit of ciphertext -> must fail GCM authentication tag check
        val tamperedCiphertext = enc1.ciphertext.copyOf()
        tamperedCiphertext[0] = (tamperedCiphertext[0].toInt() xor 0x01).toByte()
        try {
            secretBox.decrypt(EncryptedPayload(iv = enc1.iv, ciphertext = tamperedCiphertext))
            fail("Expected AEADBadTagException for tampered ciphertext")
        } catch (_: AEADBadTagException) {
            // Expected authenticated encryption failure
        }

        // Flip 1 bit of IV -> must fail GCM authentication tag check
        val tamperedIv = enc1.iv.copyOf()
        tamperedIv[0] = (tamperedIv[0].toInt() xor 0x01).toByte()
        try {
            secretBox.decrypt(EncryptedPayload(iv = tamperedIv, ciphertext = enc1.ciphertext))
            fail("Expected AEADBadTagException for tampered IV")
        } catch (_: AEADBadTagException) {
            // Expected authenticated encryption failure
        }
    }
}
