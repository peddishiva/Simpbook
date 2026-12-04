package com.shivapeddi.simpbook.core.domain.security

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Shared KMP PIN authentication & lockout engine.
 *
 * Security guarantees:
 * 1. Strictly fail-closed: missing, blank, tampered, or undecryptable stored credentials
 *    NEVER authorize access ([PinVerificationResult.CredentialUnavailable]).
 * 2. Password-based KDF: stores only PBKDF2-HMAC-SHA256 derived keys with unique 16-byte random salt.
 * 3. Serialized verification via [Mutex] so rapid concurrent attempts cannot bypass lockout throttling.
 * 4. Persisted escalating lockout cooldowns survive app restarts.
 * 5. Seamless one-time upgrade of legacy salted SHA-256 installs upon verified unlock.
 */
class PinAuthenticator(
    private val store: PinCredentialStore,
    private val keyDerivation: PinKeyDerivation,
    private val clockEpochMs: () -> Long,
    private val iterations: Int = PinLockoutPolicy.DEFAULT_PBKDF2_ITERATIONS
) {
    private val mutex = Mutex()

    suspend fun configurePin(pin: String): Result<Unit> = mutex.withLock {
        if (!PinLockoutPolicy.isValidPinFormat(pin)) {
            return@withLock Result.failure(
                IllegalArgumentException("PIN must be exactly 4 numeric digits.")
            )
        }
        return@withLock try {
            val record = createV2Record(pin)
            store.saveV2CredentialAndClearLegacy(record)
            store.saveLockoutState(PinLockoutState(failedAttempts = 0, lockoutUntilEpochMs = 0L))
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun disablePin() = mutex.withLock {
        store.clearAllPinCredentials()
    }

    suspend fun verifyPin(enteredPin: String): PinVerificationResult = mutex.withLock {
        val now = clockEpochMs()
        val snapshot = try {
            store.readSnapshot()
        } catch (_: Exception) {
            return@withLock PinVerificationResult.CredentialUnavailable
        }

        // 1. Check active lockout before checking PIN so brute-force timing/attempts are blocked immediately.
        val remainingLockoutSec = PinLockoutPolicy.remainingLockoutSeconds(
            lockoutUntilEpochMs = snapshot.lockoutState.lockoutUntilEpochMs,
            nowEpochMs = now
        )
        if (remainingLockoutSec > 0L) {
            val clampedUntil = snapshot.lockoutState.lockoutUntilEpochMs
                .coerceAtMost(now + PinLockoutPolicy.MAX_LOCKOUT_DURATION_MS)
            return@withLock PinVerificationResult.LockedOut(
                remainingSeconds = remainingLockoutSec,
                lockoutUntilEpochMs = clampedUntil
            )
        }

        // 2. Reject malformed input before performing KDF.
        if (!PinLockoutPolicy.isValidPinFormat(enteredPin)) {
            return@withLock PinVerificationResult.InvalidFormat
        }

        // 3. Fail-closed if PIN is not configured or stored v2 credential failed integrity/Keystore checks.
        if (!snapshot.isPinEnabled || snapshot.v2RecordCorrupted) {
            return@withLock PinVerificationResult.CredentialUnavailable
        }

        val v2 = snapshot.v2Record
        if (v2 != null) {
            val salt = keyDerivation.decodeBase64(v2.saltBase64)
            val expectedHash = keyDerivation.decodeBase64(v2.derivedHashBase64)
            if (salt == null || salt.isEmpty() || expectedHash == null || expectedHash.isEmpty()) {
                return@withLock PinVerificationResult.CredentialUnavailable
            }

            val candidateHash = keyDerivation.deriveKeyPbkdf2Sha256(
                pin = enteredPin,
                salt = salt,
                iterations = v2.iterations,
                keyLengthBytes = expectedHash.size
            )
            val matched = constantTimeEquals(expectedHash, candidateHash)
            candidateHash.fill(0)

            return@withLock if (matched) {
                store.saveLockoutState(PinLockoutState(failedAttempts = 0, lockoutUntilEpochMs = 0L))
                PinVerificationResult.Success
            } else {
                recordFailedAttempt(snapshot.lockoutState, now)
            }
        }

        // 4. Controlled one-time upgrade path for pre-existing legacy salted SHA-256 installs.
        // Requires BOTH non-blank hash and non-blank salt; otherwise fails strictly closed.
        val legacyHash = snapshot.legacySha256Hash?.takeIf { it.isNotBlank() }
        val legacySalt = snapshot.legacySaltBase64?.takeIf { it.isNotBlank() }
        if (legacyHash == null || legacySalt == null) {
            return@withLock PinVerificationResult.CredentialUnavailable
        }

        val computedLegacy = keyDerivation.computeLegacySha256Base64(enteredPin, legacySalt)
            ?: return@withLock PinVerificationResult.CredentialUnavailable

        val legacyMatched = constantTimeEquals(
            legacyHash.encodeToByteArray(),
            computedLegacy.encodeToByteArray()
        )
        return@withLock if (legacyMatched) {
            // Immediately migrate credential onto PBKDF2-HMAC-SHA256 + Keystore and wipe legacy keys.
            try {
                val upgraded = createV2Record(enteredPin)
                store.saveV2CredentialAndClearLegacy(upgraded)
            } catch (_: Exception) {
                // Even if migration persistence throws transiently, lockout reset proceeds below;
                // next verification will retry migration cleanly without bypassing auth.
            }
            store.saveLockoutState(PinLockoutState(failedAttempts = 0, lockoutUntilEpochMs = 0L))
            PinVerificationResult.Success
        } else {
            recordFailedAttempt(snapshot.lockoutState, now)
        }
    }

    private suspend fun recordFailedAttempt(
        previous: PinLockoutState,
        nowEpochMs: Long
    ): PinVerificationResult {
        val updatedFailures = previous.failedAttempts + 1
        val lockoutDurationMs = PinLockoutPolicy.computeLockoutDurationMs(updatedFailures)
        val lockoutUntil = if (lockoutDurationMs > 0L) nowEpochMs + lockoutDurationMs else 0L

        store.saveLockoutState(
            PinLockoutState(
                failedAttempts = updatedFailures,
                lockoutUntilEpochMs = lockoutUntil
            )
        )

        return if (lockoutDurationMs > 0L) {
            PinVerificationResult.LockedOut(
                remainingSeconds = PinLockoutPolicy.remainingLockoutSeconds(lockoutUntil, nowEpochMs),
                lockoutUntilEpochMs = lockoutUntil
            )
        } else {
            PinVerificationResult.InvalidPin(
                failedAttempts = updatedFailures,
                remainingAttemptsBeforeLockout = PinLockoutPolicy.remainingAttemptsBeforeLockout(updatedFailures)
            )
        }
    }

    private fun createV2Record(pin: String): PinCredentialRecord {
        val salt = keyDerivation.generateSalt(PinLockoutPolicy.SALT_BYTES)
        val derived = keyDerivation.deriveKeyPbkdf2Sha256(
            pin = pin,
            salt = salt,
            iterations = iterations,
            keyLengthBytes = PinLockoutPolicy.DERIVED_KEY_BYTES
        )
        return try {
            PinCredentialRecord(
                version = PinLockoutPolicy.KDF_VERSION_PBKDF2_SHA256,
                iterations = iterations,
                saltBase64 = keyDerivation.encodeBase64(salt),
                derivedHashBase64 = keyDerivation.encodeBase64(derived)
            )
        } finally {
            derived.fill(0)
        }
    }
}
