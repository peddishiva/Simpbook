package com.shivapeddi.simpbook.core.domain.security

/**
 * Outcome of verifying a shopkeeper's 4-digit PIN.
 *
 * Security invariants:
 * - Never returns [Success] when credentials are missing, corrupted, or undecryptable.
 * - Enforces retry throttling and temporary lockout via [PinLockoutPolicy].
 */
sealed interface PinVerificationResult {
    data object Success : PinVerificationResult

    /** Input was not strictly 4 ASCII digits (0-9). */
    data object InvalidFormat : PinVerificationResult

    /** PIN did not match the stored derived key. */
    data class InvalidPin(
        val failedAttempts: Int,
        val remainingAttemptsBeforeLockout: Int
    ) : PinVerificationResult

    /** Verification is temporarily blocked due to consecutive failed attempts. */
    data class LockedOut(
        val remainingSeconds: Long,
        val lockoutUntilEpochMs: Long
    ) : PinVerificationResult

    /**
     * PIN protection is enabled or queried, but no valid credential record could be loaded
     * or decrypted. Access remains strictly locked (fail-closed).
     */
    data object CredentialUnavailable : PinVerificationResult
}

/**
 * Deterministic retry throttling and escalating lockout policy for 4-digit PIN protection.
 */
object PinLockoutPolicy {
    const val PIN_LENGTH = 4
    const val KDF_VERSION_PBKDF2_SHA256 = 2
    const val DEFAULT_PBKDF2_ITERATIONS = 100_000
    const val MIN_PBKDF2_ITERATIONS = 10_000
    const val SALT_BYTES = 16
    const val DERIVED_KEY_BYTES = 32

    const val MAX_ATTEMPTS_BEFORE_LOCKOUT = 5
    const val MAX_LOCKOUT_DURATION_MS = 15 * 60 * 1000L // 15 minutes

    fun isValidPinFormat(pin: String): Boolean =
        pin.length == PIN_LENGTH && pin.all { ch -> ch in '0'..'9' }

    /**
     * Returns lockout duration in milliseconds for the given consecutive [failedAttempts] count,
     * or 0L if lockout has not been triggered yet.
     */
    fun computeLockoutDurationMs(failedAttempts: Int): Long = when {
        failedAttempts < MAX_ATTEMPTS_BEFORE_LOCKOUT -> 0L
        failedAttempts == MAX_ATTEMPTS_BEFORE_LOCKOUT -> 30_000L       // 30 seconds
        failedAttempts == MAX_ATTEMPTS_BEFORE_LOCKOUT + 1 -> 60_000L   // 1 minute
        failedAttempts == MAX_ATTEMPTS_BEFORE_LOCKOUT + 2 -> 300_000L  // 5 minutes
        else -> MAX_LOCKOUT_DURATION_MS                                // 15 minutes cap
    }

    /**
     * Returns remaining lockout wait in whole seconds (> 0 if currently locked out, else 0L).
     * Clamps any future timestamp beyond [MAX_LOCKOUT_DURATION_MS] from [nowEpochMs] so backward
     * device clock jumps cannot permanently brick access.
     */
    fun remainingLockoutSeconds(lockoutUntilEpochMs: Long, nowEpochMs: Long): Long {
        if (lockoutUntilEpochMs <= nowEpochMs) return 0L
        val clampedRemainingMs = (lockoutUntilEpochMs - nowEpochMs).coerceAtMost(MAX_LOCKOUT_DURATION_MS)
        return (clampedRemainingMs + 999L) / 1000L
    }

    fun remainingAttemptsBeforeLockout(failedAttempts: Int): Int =
        (MAX_ATTEMPTS_BEFORE_LOCKOUT - failedAttempts).coerceAtLeast(0)
}

/**
 * Versioned PBKDF2-HMAC-SHA256 credential payload stored inside platform-encrypted storage
 * (Android Keystore AES-256-GCM on Android, Keychain on iOS). Raw PINs are never stored.
 */
data class PinCredentialRecord(
    val version: Int = PinLockoutPolicy.KDF_VERSION_PBKDF2_SHA256,
    val iterations: Int = PinLockoutPolicy.DEFAULT_PBKDF2_ITERATIONS,
    val saltBase64: String,
    val derivedHashBase64: String
) {
    fun encode(): String = "$version|$iterations|$saltBase64|$derivedHashBase64"

    companion object {
        fun decodeOrNull(encoded: String): PinCredentialRecord? {
            val parts = encoded.split("|")
            if (parts.size != 4) return null
            val version = parts[0].toIntOrNull() ?: return null
            val iterations = parts[1].toIntOrNull() ?: return null
            val salt = parts[2].trim()
            val hash = parts[3].trim()
            if (version != PinLockoutPolicy.KDF_VERSION_PBKDF2_SHA256) return null
            if (iterations < PinLockoutPolicy.MIN_PBKDF2_ITERATIONS) return null
            if (salt.isEmpty() || hash.isEmpty()) return null
            return PinCredentialRecord(
                version = version,
                iterations = iterations,
                saltBase64 = salt,
                derivedHashBase64 = hash
            )
        }
    }
}

/**
 * Persisted retry throttling & lockout metadata.
 */
data class PinLockoutState(
    val failedAttempts: Int = 0,
    val lockoutUntilEpochMs: Long = 0L
)

/**
 * Point-in-time snapshot of stored PIN state read from the platform [PinCredentialStore].
 */
data class PinSecuritySnapshot(
    val isPinEnabled: Boolean,
    val v2Record: PinCredentialRecord?,
    val v2RecordCorrupted: Boolean = false,
    val legacySha256Hash: String? = null,
    val legacySaltBase64: String? = null,
    val lockoutState: PinLockoutState = PinLockoutState()
)

/**
 * Platform-independent cryptographic contract for PBKDF2-HMAC-SHA256 key derivation
 * and secure salt generation. Implemented per platform (JVM/Android JCA, iOS CommonCrypto).
 */
interface PinKeyDerivation {
    fun generateSalt(sizeBytes: Int = PinLockoutPolicy.SALT_BYTES): ByteArray

    fun deriveKeyPbkdf2Sha256(
        pin: String,
        salt: ByteArray,
        iterations: Int = PinLockoutPolicy.DEFAULT_PBKDF2_ITERATIONS,
        keyLengthBytes: Int = PinLockoutPolicy.DERIVED_KEY_BYTES
    ): ByteArray

    /**
     * Optional one-time legacy v1 verifier strictly used to migrate pre-existing salted SHA-256
     * PIN installs onto PBKDF2-HMAC-SHA256 + Keystore on first valid unlock.
     */
    fun computeLegacySha256Base64(pin: String, saltBase64: String): String? = null

    fun encodeBase64(bytes: ByteArray): String

    fun decodeBase64(encoded: String): ByteArray?
}

/**
 * Platform-independent secure storage contract for PIN credentials and lockout state.
 * Android implementation encrypts credentials with Android Keystore AES-256-GCM;
 * iOS implementation will persist credentials in iOS Keychain.
 */
interface PinCredentialStore {
    suspend fun readSnapshot(): PinSecuritySnapshot

    suspend fun saveV2CredentialAndClearLegacy(record: PinCredentialRecord)

    suspend fun saveLockoutState(state: PinLockoutState)

    suspend fun clearAllPinCredentials()
}

/**
 * Pure-Kotlin constant-time byte comparison to avoid timing side channels during PIN hash checks.
 */
fun constantTimeEquals(first: ByteArray, second: ByteArray): Boolean {
    if (first.size != second.size || first.isEmpty()) return false
    var diff = 0
    for (i in first.indices) {
        diff = diff or (first[i].toInt() xor second[i].toInt())
    }
    return diff == 0
}
