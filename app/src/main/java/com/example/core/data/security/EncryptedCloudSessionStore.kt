package com.example.core.data.security

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.shivapeddi.simpbook.core.data.sync.CloudSessionPayloadCodec
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionReadResult
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Context.cloudSessionDataStore: DataStore<Preferences> by preferencesDataStore(
    name = EncryptedCloudSessionStore.DATASTORE_NAME
)

/**
 * Android Keystore AES-256-GCM encrypted store for cloud authentication sessions.
 *
 * Security invariants:
 * - Persisted in a dedicated DataStore (`datastore/simpbook_cloud_session.preferences_pb`)
 *   excluded from Android Auto Backup (`backup_rules.xml`) and cloud/device transfer
 *   (`data_extraction_rules.xml`).
 * - Access tokens and refresh tokens are NEVER stored in plaintext, Room, or logs.
 * - Uses randomized 12-byte GCM IVs per write via [SecretBoxCipher] (`AndroidKeystoreSecretBox`).
 * - Strictly fail-closed: any missing IV, malformed Base64, tampered ciphertext, GCM tag mismatch,
 *   or corrupted JSON immediately wipes the unreadable session store and returns
 *   [CloudSessionReadResult.CorruptedCleared] without touching local Room ledger data.
 */
class EncryptedCloudSessionStore(
    private val dataStore: DataStore<Preferences>,
    private val secretBox: SecretBoxCipher = AndroidKeystoreSecretBox(KEY_ALIAS)
) : CloudSessionStore {

    constructor(
        context: Context,
        secretBox: SecretBoxCipher = AndroidKeystoreSecretBox(KEY_ALIAS)
    ) : this(
        dataStore = context.applicationContext.cloudSessionDataStore,
        secretBox = secretBox
    )

    private val ioMutex = Mutex()

    override suspend fun readSession(): CloudSessionReadResult = ioMutex.withLock {
        val prefs = try {
            dataStore.data.first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            clearInternal()
            return@withLock CloudSessionReadResult.CorruptedCleared(
                reason = "Encrypted session DataStore read failed: ${e::class.simpleName}"
            )
        }

        val ciphertextB64 = prefs[KEY_SESSION_CIPHERTEXT]
        val ivB64 = prefs[KEY_SESSION_IV]
        val schemaVersion = prefs[KEY_SESSION_SCHEMA]

        if (ciphertextB64.isNullOrBlank() && ivB64.isNullOrBlank() && schemaVersion == null) {
            return@withLock CloudSessionReadResult.Empty
        }

        if (schemaVersion != STORAGE_SCHEMA_VERSION || ciphertextB64.isNullOrBlank() || ivB64.isNullOrBlank()) {
            clearInternal()
            return@withLock CloudSessionReadResult.CorruptedCleared(
                reason = "Incomplete or unsupported encrypted cloud session envelope."
            )
        }

        val ciphertextBytes = decodeBase64Strict(ciphertextB64)
        val ivBytes = decodeBase64Strict(ivB64)
        if (ciphertextBytes == null || ivBytes == null || ivBytes.size != GCM_IV_LENGTH_BYTES || ciphertextBytes.isEmpty()) {
            clearInternal()
            return@withLock CloudSessionReadResult.CorruptedCleared(
                reason = "Malformed Base64 or invalid AES-GCM IV/ciphertext envelope."
            )
        }

        val decrypted = try {
            secretBox.decrypt(EncryptedPayload(iv = ivBytes, ciphertext = ciphertextBytes))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            clearInternal()
            return@withLock CloudSessionReadResult.CorruptedCleared(
                reason = "AES-GCM decryption failed (${e::class.simpleName}); session cleared."
            )
        }

        val session = try {
            CloudSessionPayloadCodec.decodeFromBytesOrNull(decrypted)
        } finally {
            decrypted.fill(0)
        }

        if (session == null) {
            clearInternal()
            return@withLock CloudSessionReadResult.CorruptedCleared(
                reason = "Decrypted cloud session payload failed structural validation."
            )
        }

        CloudSessionReadResult.Present(session)
    }

    override suspend fun saveSession(session: CloudAuthSession) {
        ioMutex.withLock {
            val plaintext = CloudSessionPayloadCodec.encodeToBytes(session)
            val encrypted = try {
                secretBox.encrypt(plaintext)
            } finally {
                plaintext.fill(0)
            }
            require(encrypted.iv.size == GCM_IV_LENGTH_BYTES && encrypted.ciphertext.isNotEmpty()) {
                "Cipher returned an invalid AES-GCM payload."
            }

            val ciphertextB64 = encodeBase64(encrypted.ciphertext)
            val ivB64 = encodeBase64(encrypted.iv)

            dataStore.edit { prefs ->
                prefs[KEY_SESSION_SCHEMA] = STORAGE_SCHEMA_VERSION
                prefs[KEY_SESSION_CIPHERTEXT] = ciphertextB64
                prefs[KEY_SESSION_IV] = ivB64
            }
        }
    }

    override suspend fun clearSession() {
        ioMutex.withLock {
            clearInternal()
        }
    }

    private suspend fun clearInternal() {
        runCatching {
            dataStore.edit { prefs ->
                prefs.clear()
            }
        }
    }

    companion object {
        const val DATASTORE_NAME = "simpbook_cloud_session"
        const val KEY_ALIAS = "simpbook_cloud_session_key_v1"

        internal val KEY_SESSION_SCHEMA = intPreferencesKey("cloud_session_v1_schema")
        internal val KEY_SESSION_CIPHERTEXT = stringPreferencesKey("cloud_session_v1_ciphertext")
        internal val KEY_SESSION_IV = stringPreferencesKey("cloud_session_v1_iv")

        private const val STORAGE_SCHEMA_VERSION = 1
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val BASE64_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        internal fun encodeBase64(bytes: ByteArray): String {
            if (bytes.isEmpty()) return ""
            val out = StringBuilder(((bytes.size + 2) / 3) * 4)
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i].toInt() and 0xFF
                val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
                val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
                val remaining = bytes.size - i

                out.append(BASE64_ALPHABET[(b0 shr 2) and 0x3F])
                out.append(BASE64_ALPHABET[((b0 shl 4) or (b1 shr 4)) and 0x3F])
                if (remaining > 1) {
                    out.append(BASE64_ALPHABET[((b1 shl 2) or (b2 shr 6)) and 0x3F])
                } else {
                    out.append('=')
                }
                if (remaining > 2) {
                    out.append(BASE64_ALPHABET[b2 and 0x3F])
                } else {
                    out.append('=')
                }
                i += 3
            }
            return out.toString()
        }

        internal fun decodeBase64Strict(encoded: String): ByteArray? {
            val clean = encoded.trim()
            if (clean.isEmpty() || clean.length % 4 != 0) return null

            var padding = 0
            if (clean.endsWith("==")) padding = 2 else if (clean.endsWith("=")) padding = 1

            val outLen = (clean.length / 4) * 3 - padding
            if (outLen <= 0) return null
            val out = ByteArray(outLen)
            var outIdx = 0

            var i = 0
            while (i < clean.length) {
                val c0 = decodeBase64Char(clean[i])
                val c1 = decodeBase64Char(clean[i + 1])
                val isLastBlock = i + 4 == clean.length
                val ch2 = clean[i + 2]
                val ch3 = clean[i + 3]

                val c2 = if (isLastBlock && ch2 == '=' && ch3 == '=') 0 else decodeBase64Char(ch2)
                val c3 = if (isLastBlock && ch3 == '=') 0 else decodeBase64Char(ch3)
                if (c0 < 0 || c1 < 0 || c2 < 0 || c3 < 0) return null

                val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
                out[outIdx++] = ((triple shr 16) and 0xFF).toByte()
                if (outIdx < outLen) out[outIdx++] = ((triple shr 8) and 0xFF).toByte()
                if (outIdx < outLen) out[outIdx++] = (triple and 0xFF).toByte()
                i += 4
            }
            return out
        }

        private fun decodeBase64Char(ch: Char): Int = when (ch) {
            in 'A'..'Z' -> ch - 'A'
            in 'a'..'z' -> ch - 'a' + 26
            in '0'..'9' -> ch - '0' + 52
            '+' -> 62
            '/' -> 63
            else -> -1
        }
    }
}
