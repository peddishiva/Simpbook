package com.example.core.data.security

import com.shivapeddi.simpbook.core.domain.security.PinKeyDerivation
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Android/JVM PBKDF2-HMAC-SHA256 implementation of [PinKeyDerivation].
 *
 * Compatibility:
 * - Uses native `SecretKeyFactory("PBKDF2WithHmacSHA256")` when available (Android API 26+ and JVM).
 * - Falls back seamlessly to exact RFC 2898 §5.2 PBKDF2-HMAC-SHA256 using `HmacSHA256` on Android
 *   API 24-25 so `minSdk = 24` devices produce bit-for-bit identical derived keys without crashes.
 */
@OptIn(ExperimentalEncodingApi::class)
class Pbkdf2PinKeyDerivation : PinKeyDerivation {

    private val secureRandom = SecureRandom()

    override fun generateSalt(sizeBytes: Int): ByteArray {
        require(sizeBytes >= 16) { "Salt must be at least 16 bytes." }
        return ByteArray(sizeBytes).also { secureRandom.nextBytes(it) }
    }

    override fun deriveKeyPbkdf2Sha256(
        pin: String,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int
    ): ByteArray {
        require(salt.isNotEmpty()) { "Salt must not be empty." }
        require(iterations > 0) { "Iterations must be positive." }
        require(keyLengthBytes > 0) { "Key length must be positive." }

        val pinChars = pin.toCharArray()
        return try {
            deriveKeyViaSecretKeyFactory(pinChars, salt, iterations, keyLengthBytes)
        } catch (_: NoSuchAlgorithmException) {
            deriveKeyViaHmacSha256Rfc2898(
                passwordBytes = pin.toByteArray(Charsets.UTF_8),
                salt = salt,
                iterations = iterations,
                keyLengthBytes = keyLengthBytes
            )
        } finally {
            pinChars.fill('\u0000')
        }
    }

    override fun computeLegacySha256Base64(pin: String, saltBase64: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val combined = "$saltBase64:$pin".toByteArray(Charsets.UTF_8)
        return try {
            encodeBase64(digest.digest(combined))
        } finally {
            combined.fill(0)
        }
    }

    override fun encodeBase64(bytes: ByteArray): String = Base64.Default.encode(bytes)

    override fun decodeBase64(encoded: String): ByteArray? = try {
        Base64.Default.decode(encoded.trim())
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun deriveKeyViaSecretKeyFactory(
        pinChars: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int
    ): ByteArray {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(pinChars, salt, iterations, keyLengthBytes * 8)
        return try {
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    internal fun deriveKeyViaHmacSha256Rfc2898(
        passwordBytes: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(passwordBytes, "HmacSHA256"))
        val hashLen = mac.macLength
        val blockCount = (keyLengthBytes + hashLen - 1) / hashLen
        val output = ByteArray(blockCount * hashLen)
        val saltWithBlockIndex = ByteArray(salt.size + 4)
        salt.copyInto(saltWithBlockIndex, destinationOffset = 0)

        var outputOffset = 0
        for (block in 1..blockCount) {
            saltWithBlockIndex[salt.size] = ((block ushr 24) and 0xFF).toByte()
            saltWithBlockIndex[salt.size + 1] = ((block ushr 16) and 0xFF).toByte()
            saltWithBlockIndex[salt.size + 2] = ((block ushr 8) and 0xFF).toByte()
            saltWithBlockIndex[salt.size + 3] = (block and 0xFF).toByte()

            var u = mac.doFinal(saltWithBlockIndex)
            val t = u.copyOf()
            for (iter in 2..iterations) {
                u = mac.doFinal(u)
                for (j in t.indices) {
                    t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                }
            }
            t.copyInto(output, destinationOffset = outputOffset)
            outputOffset += hashLen
        }

        passwordBytes.fill(0)
        return output.copyOf(keyLengthBytes)
    }
}
