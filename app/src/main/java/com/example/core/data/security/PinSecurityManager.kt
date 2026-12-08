package com.example.core.data.security

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.AppThemeMode
import com.shivapeddi.simpbook.core.domain.security.PinAuthenticator
import com.shivapeddi.simpbook.core.domain.security.PinCredentialRecord
import com.shivapeddi.simpbook.core.domain.security.PinCredentialStore
import com.shivapeddi.simpbook.core.domain.security.PinKeyDerivation
import com.shivapeddi.simpbook.core.domain.security.PinLockoutPolicy
import com.shivapeddi.simpbook.core.domain.security.PinLockoutState
import com.shivapeddi.simpbook.core.domain.security.PinSecuritySnapshot
import com.shivapeddi.simpbook.core.domain.security.PinVerificationResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext

private val Context.simpbookDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "simpbook_merchant_prefs"
)

/**
 * Manages merchant preferences (selected interface/voice language, shop name, TTS voice output toggle)
 * and hardened shopkeeper PIN authentication backed by:
 * - PBKDF2-HMAC-SHA256 (100,000 iterations + 16-byte random salt)
 * - Android Keystore AES-256-GCM authenticated encryption at rest
 * - Persistent escalating retry throttling and lockout protection
 * - Strict fail-closed verification (missing or corrupted credentials never authorize access)
 */
interface MerchantSecurityController {
    val selectedLanguageFlow: Flow<AppLanguage>
    val shopNameFlow: Flow<String>
    val isPinEnabledFlow: Flow<Boolean>
    val isVoiceResponseEnabledFlow: Flow<Boolean>
    val hasRequestedMicPermissionFlow: Flow<Boolean>
        get() = flowOf(false)
    val themeModeFlow: Flow<AppThemeMode>
        get() = flowOf(AppThemeMode.LIGHT)
    fun getCachedInitialThemeMode(): AppThemeMode = AppThemeMode.LIGHT
    suspend fun setLanguage(language: AppLanguage)
    suspend fun setShopName(shopName: String)
    suspend fun setVoiceResponseEnabled(enabled: Boolean)
    suspend fun setThemeMode(mode: AppThemeMode) {}
    suspend fun markMicPermissionRequested() {}
    suspend fun configurePin(pin: String): Result<Unit>
    suspend fun disablePin()
    suspend fun verifyPinDetailed(enteredPin: String): PinVerificationResult
    suspend fun verifyPin(enteredPin: String): Boolean
}

class PinSecurityManager(
    private val context: Context,
    private val secretBox: SecretBoxCipher = AndroidKeystoreSecretBox(),
    private val keyDerivation: PinKeyDerivation = Pbkdf2PinKeyDerivation(),
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val cryptoDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val pbkdf2Iterations: Int = PinLockoutPolicy.DEFAULT_PBKDF2_ITERATIONS
) : MerchantSecurityController {

    companion object {
        private val KEY_LANGUAGE_CODE = stringPreferencesKey("language_code")
        private val KEY_SHOP_NAME = stringPreferencesKey("shop_name")
        private val KEY_VOICE_RESPONSE_ENABLED = booleanPreferencesKey("voice_response_enabled")
        private val KEY_MIC_PERMISSION_REQUESTED = booleanPreferencesKey("mic_permission_requested")
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")

        // PIN security keys (v2 Keystore-encrypted PBKDF2 record + persistent lockout metadata)
        private val KEY_PIN_ENABLED = booleanPreferencesKey("pin_enabled")
        private val KEY_PIN_V2_CIPHERTEXT = stringPreferencesKey("pin_v2_ciphertext")
        private val KEY_PIN_V2_IV = stringPreferencesKey("pin_v2_iv")
        private val KEY_PIN_FAILED_ATTEMPTS = intPreferencesKey("pin_failed_attempts")
        private val KEY_PIN_LOCKOUT_UNTIL = longPreferencesKey("pin_lockout_until_epoch_ms")

        // Legacy v1 keys retained read-only strictly for one-time migration on valid unlock, then wiped
        private val KEY_LEGACY_PIN_HASH = stringPreferencesKey("pin_sha256_hash")
        private val KEY_LEGACY_PIN_SALT = stringPreferencesKey("pin_salt")

        // Startup-only cache for initial frame theme before DataStore's first async emission.
        // DataStore (KEY_THEME_MODE) remains the sole authoritative source of truth.
        internal const val THEME_STARTUP_CACHE_PREFS = "simpbook_theme_startup_cache"
        internal const val KEY_CACHED_THEME_MODE = "cached_theme_mode"

        internal fun parseStrictThemeModeOrNull(raw: String?): AppThemeMode? = when (raw?.trim()?.lowercase()) {
            AppThemeMode.LIGHT.code -> AppThemeMode.LIGHT
            AppThemeMode.DARK.code -> AppThemeMode.DARK
            else -> null
        }
    }

    private fun readThemeStartupCacheOrNull(): AppThemeMode? = runCatching {
        val prefs = context.applicationContext.getSharedPreferences(
            THEME_STARTUP_CACHE_PREFS,
            Context.MODE_PRIVATE
        )
        parseStrictThemeModeOrNull(prefs.getString(KEY_CACHED_THEME_MODE, null))
    }.getOrNull()

    private fun writeThemeStartupCacheSafely(mode: AppThemeMode) {
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(
                THEME_STARTUP_CACHE_PREFS,
                Context.MODE_PRIVATE
            )
            val existing = prefs.getString(KEY_CACHED_THEME_MODE, null)
            if (existing != mode.code) {
                prefs.edit().putString(KEY_CACHED_THEME_MODE, mode.code).apply()
            }
        }
    }

    private val credentialStore = object : PinCredentialStore {
        override suspend fun readSnapshot(): PinSecuritySnapshot {
            val prefs = context.simpbookDataStore.data.first()
            val isEnabled = prefs[KEY_PIN_ENABLED] == true
            val failedAttempts = (prefs[KEY_PIN_FAILED_ATTEMPTS] ?: 0).coerceAtLeast(0)
            val lockoutUntil = (prefs[KEY_PIN_LOCKOUT_UNTIL] ?: 0L).coerceAtLeast(0L)
            val lockoutState = PinLockoutState(
                failedAttempts = failedAttempts,
                lockoutUntilEpochMs = lockoutUntil
            )

            val ciphertextB64 = prefs[KEY_PIN_V2_CIPHERTEXT]
            val ivB64 = prefs[KEY_PIN_V2_IV]
            val hasAnyV2Material = !ciphertextB64.isNullOrBlank() || !ivB64.isNullOrBlank()

            var decodedV2: PinCredentialRecord? = null
            var v2Corrupted = false

            if (hasAnyV2Material) {
                val ciphertextBytes = ciphertextB64?.let { keyDerivation.decodeBase64(it) }
                val ivBytes = ivB64?.let { keyDerivation.decodeBase64(it) }
                if (ciphertextBytes == null || ivBytes == null) {
                    v2Corrupted = true
                } else {
                    try {
                        val decrypted = secretBox.decrypt(
                            EncryptedPayload(iv = ivBytes, ciphertext = ciphertextBytes)
                        )
                        val record = try {
                            PinCredentialRecord.decodeOrNull(decrypted.decodeToString())
                        } finally {
                            decrypted.fill(0)
                        }
                        if (record != null) {
                            decodedV2 = record
                        } else {
                            v2Corrupted = true
                        }
                    } catch (_: Exception) {
                        v2Corrupted = true
                    }
                }
            }

            return PinSecuritySnapshot(
                isPinEnabled = isEnabled,
                v2Record = decodedV2,
                v2RecordCorrupted = v2Corrupted,
                legacySha256Hash = prefs[KEY_LEGACY_PIN_HASH],
                legacySaltBase64 = prefs[KEY_LEGACY_PIN_SALT],
                lockoutState = lockoutState
            )
        }

        override suspend fun saveV2CredentialAndClearLegacy(record: PinCredentialRecord) {
            val plaintext = record.encode().encodeToByteArray()
            val encrypted = try {
                secretBox.encrypt(plaintext)
            } finally {
                plaintext.fill(0)
            }
            val ciphertextB64 = keyDerivation.encodeBase64(encrypted.ciphertext)
            val ivB64 = keyDerivation.encodeBase64(encrypted.iv)

            context.simpbookDataStore.edit { prefs ->
                prefs[KEY_PIN_V2_CIPHERTEXT] = ciphertextB64
                prefs[KEY_PIN_V2_IV] = ivB64
                prefs[KEY_PIN_ENABLED] = true
                prefs.remove(KEY_LEGACY_PIN_HASH)
                prefs.remove(KEY_LEGACY_PIN_SALT)
            }
        }

        override suspend fun saveLockoutState(state: PinLockoutState) {
            context.simpbookDataStore.edit { prefs ->
                prefs[KEY_PIN_FAILED_ATTEMPTS] = state.failedAttempts.coerceAtLeast(0)
                prefs[KEY_PIN_LOCKOUT_UNTIL] = state.lockoutUntilEpochMs.coerceAtLeast(0L)
            }
        }

        override suspend fun clearAllPinCredentials() {
            context.simpbookDataStore.edit { prefs ->
                prefs.remove(KEY_PIN_V2_CIPHERTEXT)
                prefs.remove(KEY_PIN_V2_IV)
                prefs.remove(KEY_LEGACY_PIN_HASH)
                prefs.remove(KEY_LEGACY_PIN_SALT)
                prefs[KEY_PIN_FAILED_ATTEMPTS] = 0
                prefs[KEY_PIN_LOCKOUT_UNTIL] = 0L
                prefs[KEY_PIN_ENABLED] = false
            }
        }
    }

    private val authenticator = PinAuthenticator(
        store = credentialStore,
        keyDerivation = keyDerivation,
        clockEpochMs = clockEpochMs,
        iterations = pbkdf2Iterations
    )

    override val selectedLanguageFlow: Flow<AppLanguage> = context.simpbookDataStore.data.map { prefs ->
        val code = prefs[KEY_LANGUAGE_CODE] ?: AppLanguage.ENGLISH.code
        AppLanguage.fromCode(code)
    }

    override val shopNameFlow: Flow<String> = context.simpbookDataStore.data.map { prefs ->
        prefs[KEY_SHOP_NAME] ?: "Sri Lakshmi Kirana & General Store"
    }

    /**
     * Fail-closed: whenever PIN protection is enabled, missing or corrupted credential records
     * do NOT silently disable the lock screen.
     */
    override val isPinEnabledFlow: Flow<Boolean> = context.simpbookDataStore.data.map { prefs ->
        prefs[KEY_PIN_ENABLED] == true
    }

    override val isVoiceResponseEnabledFlow: Flow<Boolean> = context.simpbookDataStore.data.map { prefs ->
        prefs[KEY_VOICE_RESPONSE_ENABLED] ?: true
    }

    override val hasRequestedMicPermissionFlow: Flow<Boolean> = context.simpbookDataStore.data.map { prefs ->
        prefs[KEY_MIC_PERMISSION_REQUESTED] == true
    }

    override val themeModeFlow: Flow<AppThemeMode> = context.simpbookDataStore.data
        .map { prefs -> AppThemeMode.fromCode(prefs[KEY_THEME_MODE]) }
        .onEach { authoritativeMode ->
            // Continuously reconcile startup cache to the authoritative DataStore value so stores never diverge.
            writeThemeStartupCacheSafely(authoritativeMode)
        }

    override fun getCachedInitialThemeMode(): AppThemeMode =
        readThemeStartupCacheOrNull() ?: AppThemeMode.LIGHT

    override suspend fun setLanguage(language: AppLanguage) {
        context.simpbookDataStore.edit { prefs ->
            prefs[KEY_LANGUAGE_CODE] = language.code
        }
    }

    override suspend fun setShopName(shopName: String) {
        val clean = shopName.trim().ifEmpty { "My Kirana Bahi Khata" }
        context.simpbookDataStore.edit { prefs ->
            prefs[KEY_SHOP_NAME] = clean
        }
    }

    override suspend fun setVoiceResponseEnabled(enabled: Boolean) {
        context.simpbookDataStore.edit { prefs ->
            prefs[KEY_VOICE_RESPONSE_ENABLED] = enabled
        }
    }

    override suspend fun setThemeMode(mode: AppThemeMode) {
        // DataStore is authoritative: commit to DataStore first, then mirror to startup cache on success.
        context.simpbookDataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = mode.code
        }
        writeThemeStartupCacheSafely(mode)
    }

    override suspend fun markMicPermissionRequested() {
        context.simpbookDataStore.edit { prefs ->
            prefs[KEY_MIC_PERMISSION_REQUESTED] = true
        }
    }

    /**
     * Derives a PBKDF2-HMAC-SHA256 hash with a random 16-byte salt, encrypts the credential record
     * via Android Keystore AES-256-GCM, and clears any legacy SHA-256 entries.
     */
    override suspend fun configurePin(pin: String): Result<Unit> = withContext(cryptoDispatcher) {
        authenticator.configurePin(pin)
    }

    override suspend fun disablePin() {
        authenticator.disablePin()
    }

    /**
     * Verifies the entered PIN with lockout enforcement and returns detailed failure/cooldown state.
     */
    override suspend fun verifyPinDetailed(enteredPin: String): PinVerificationResult =
        withContext(cryptoDispatcher) {
            authenticator.verifyPin(enteredPin)
        }

    /**
     * Strictly fail-closed boolean verifier. Returns `true` ONLY when the entered PIN matches
     * a verified stored credential and the account is not locked out.
     */
    override suspend fun verifyPin(enteredPin: String): Boolean =
        verifyPinDetailed(enteredPin) is PinVerificationResult.Success
}
