package com.shivapeddi.simpbook.core.data.sync

/**
 * Validated client-side Supabase project configuration.
 *
 * Security invariants:
 * - Requires strict `https://` transport; plaintext `http://` is rejected.
 * - Rejects placeholder values and strictly forbids `service_role` or `sb_secret_` keys
 *   on client devices.
 * - Redacts [publishableKey] in [toString].
 */
data class SupabaseConfig(
    val projectUrl: String,
    val publishableKey: String
) {
    init {
        require(isValidHttpsProjectUrl(projectUrl)) {
            "Supabase projectUrl must be a valid HTTPS URL without placeholder values."
        }
        require(isValidClientKey(publishableKey)) {
            "Supabase publishableKey must be a valid non-secret client key."
        }
    }

    val normalizedProjectUrl: String = projectUrl.trim().trimEnd('/')

    fun otpUrl(): String = "$normalizedProjectUrl/auth/v1/otp"

    fun verifyUrl(): String = "$normalizedProjectUrl/auth/v1/verify"

    fun tokenRefreshUrl(): String = "$normalizedProjectUrl/auth/v1/token?grant_type=refresh_token"

    fun logoutUrl(): String = "$normalizedProjectUrl/auth/v1/logout?scope=local"

    fun rpcUrl(functionName: String): String {
        val cleanName = functionName.trim()
        require(cleanName.isNotEmpty() && cleanName.all { it.isLetterOrDigit() || it == '_' }) {
            "Invalid Supabase RPC function name: $functionName"
        }
        return "$normalizedProjectUrl/rest/v1/rpc/$cleanName"
    }

    override fun toString(): String =
        "SupabaseConfig(projectUrl='$normalizedProjectUrl', publishableKey='[REDACTED]')"

    companion object {
        private val PLACEHOLDER_TOKENS = listOf(
            "your_supabase",
            "your-project",
            "replace_me",
            "placeholder",
            "changeme",
            "example.supabase.co"
        )

        fun fromBuildValues(rawUrl: String?, rawKey: String?): SupabaseConfig? =
            validate(rawUrl, rawKey).getOrNull()

        fun validate(rawUrl: String?, rawKey: String?): Result<SupabaseConfig> {
            val trimmedUrl = rawUrl?.trim()?.trimEnd('/').orEmpty()
            val trimmedKey = rawKey?.trim().orEmpty()

            if (!isValidHttpsProjectUrl(trimmedUrl)) {
                return Result.failure(
                    IllegalArgumentException("Supabase URL must be a valid HTTPS project URL.")
                )
            }
            if (isForbiddenSecretKey(trimmedKey)) {
                return Result.failure(
                    IllegalArgumentException("Supabase secret or service_role keys are strictly forbidden on client devices.")
                )
            }
            if (!isValidClientKey(trimmedKey)) {
                return Result.failure(
                    IllegalArgumentException("Supabase publishable/anon key is missing or contains a placeholder value.")
                )
            }

            return Result.success(
                SupabaseConfig(
                    projectUrl = trimmedUrl,
                    publishableKey = trimmedKey
                )
            )
        }

        internal fun isValidHttpsProjectUrl(url: String): Boolean {
            val trimmed = url.trim().trimEnd('/')
            if (!trimmed.startsWith("https://", ignoreCase = true)) return false
            val hostAndPath = trimmed.substringAfter("://")
            if (hostAndPath.isBlank() || hostAndPath.contains(' ')) return false
            val host = hostAndPath.substringBefore('/').substringBefore('?').substringBefore('#')
            if (host.isBlank() || !host.contains('.')) return false
            val lower = trimmed.lowercase()
            if (PLACEHOLDER_TOKENS.any { lower.contains(it) }) return false
            return true
        }

        internal fun isForbiddenSecretKey(key: String): Boolean {
            val trimmed = key.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.startsWith("sb_secret_", ignoreCase = true)) return true
            if (trimmed.lowercase().contains("service_role")) return true

            // Inspect JWT payload claim `"role"` if key is a 3-segment JWT
            val segments = trimmed.split('.')
            if (segments.size == 3 && segments.all { it.isNotEmpty() }) {
                val payloadText = decodeBase64UrlToStringOrNull(segments[1])
                if (payloadText != null) {
                    val compact = payloadText.replace(" ", "").lowercase()
                    if (compact.contains("\"role\":\"service_role\"")) {
                        return true
                    }
                }
            }
            return false
        }

        internal fun isValidClientKey(key: String): Boolean {
            val trimmed = key.trim()
            if (trimmed.length < 16 || trimmed.contains(' ')) return false
            val lower = trimmed.lowercase()
            if (PLACEHOLDER_TOKENS.any { lower.contains(it) }) return false
            if (isForbiddenSecretKey(trimmed)) return false
            return true
        }

        private fun decodeBase64UrlToStringOrNull(segment: String): String? {
            return runCatching {
                val decoded = decodeBase64Url(segment) ?: return null
                decoded.decodeToString()
            }.getOrNull()
        }

        private fun decodeBase64Url(input: String): ByteArray? {
            val clean = input.trimEnd('=')
            if (clean.isEmpty()) return ByteArray(0)
            val output = ByteArray((clean.length * 3) / 4)
            var outIdx = 0
            var buffer = 0
            var bitsCollected = 0

            for (ch in clean) {
                val value = when (ch) {
                    in 'A'..'Z' -> ch - 'A'
                    in 'a'..'z' -> ch - 'a' + 26
                    in '0'..'9' -> ch - '0' + 52
                    '-', '+' -> 62
                    '_', '/' -> 63
                    else -> return null
                }
                buffer = (buffer shl 6) or value
                bitsCollected += 6
                if (bitsCollected >= 8) {
                    bitsCollected -= 8
                    if (outIdx < output.size) {
                        output[outIdx++] = ((buffer shr bitsCollected) and 0xFF).toByte()
                    }
                }
            }
            return output.copyOf(outIdx)
        }
    }
}
