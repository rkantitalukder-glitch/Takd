package com.example.license

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class LicenseDuration(
    val code: String,
    val label: String,
    val durationMs: Long?
) {
    TEN_MINUTES("10M", "10 Mins", 10L * 60_000L),
    TWENTY_MINUTES("20M", "20 Mins", 20L * 60_000L),
    DAYS_7("7D", "7 Days", 7L * 24L * 60L * 60_000L),
    DAYS_15("15D", "15 Days", 15L * 24L * 60L * 60_000L),
    DAYS_30("30D", "30 Days", 30L * 24L * 60L * 60_000L),
    LIFETIME("LT", "Lifetime", null);

    companion object {
        fun fromCode(raw: String?): LicenseDuration? =
            entries.firstOrNull { it.code.equals(raw?.trim(), ignoreCase = true) }
    }
}

data class StoredLicenseRecord(
    val key: String = "",
    val activatedAtMs: Long = 0L,
    val history: Map<String, Long> = emptyMap()
)

data class LicenseStatus(
    val isValid: Boolean,
    val isExpired: Boolean = false,
    val key: String = "",
    val duration: LicenseDuration? = null,
    val activatedAtMs: Long = 0L,
    val expiresAtMs: Long? = null,
    val errorMessage: String? = null
) {
    fun remainingMs(nowMs: Long = System.currentTimeMillis()): Long? {
        val exp = expiresAtMs ?: return null
        return (exp - nowMs).coerceAtLeast(0L)
    }

    fun formatRemaining(nowMs: Long = System.currentTimeMillis()): String {
        if (!isValid) {
            return if (isExpired) "Expired" else "Locked"
        }
        val rem = remainingMs(nowMs) ?: return "Lifetime Unlimited"
        val totalSec = (rem / 1000L).coerceAtLeast(0L)
        val days = totalSec / 86_400L
        val hours = (totalSec % 86_400L) / 3_600L
        val mins = (totalSec % 3_600L) / 60L
        val secs = totalSec % 60L
        return when {
            days > 0L -> "${days}d ${hours}h ${mins}m"
            hours > 0L -> "${hours}h ${mins}m ${secs}s"
            else -> "%02dm %02ds".format(mins, secs)
        }
    }
}

object LicenseManager {
    private const val PREFIX = "AUTO"
    private const val NONCE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val HMAC_SECRET = "AutoTask::License::v2::9b154027-meta-2026"
    private val secureRandom = SecureRandom()

    fun normalizeKey(rawKey: String): String =
        rawKey.trim().uppercase().replace(Regex("\\s+"), "")

    fun generateKey(
        duration: LicenseDuration,
        issuedAtMs: Long = System.currentTimeMillis()
    ): String {
        val issuedB36 = issuedAtMs.coerceAtLeast(1L).toString(36).uppercase()
        val nonce = buildString(4) {
            repeat(4) {
                append(NONCE_CHARS[secureRandom.nextInt(NONCE_CHARS.length)])
            }
        }
        val payload = "${duration.code}-$issuedB36-$nonce"
        val sig = computeSignature(payload)
        return "$PREFIX-$payload-$sig"
    }

    fun parseDuration(rawKey: String): LicenseDuration? {
        val normalized = normalizeKey(rawKey)
        val parts = normalized.split("-")
        if (parts.size != 5 || parts[0] != PREFIX) return null
        val duration = LicenseDuration.fromCode(parts[1]) ?: return null
        val issuedB36 = parts[2]
        val nonce = parts[3]
        val sig = parts[4]
        val issuedAt = issuedB36.toLongOrNull(36) ?: return null
        if (issuedAt <= 0L || nonce.length != 4 || sig.length != 8) return null
        val expectedSig = computeSignature("${duration.code}-$issuedB36-$nonce")
        return if (constantTimeEquals(sig, expectedSig)) duration else null
    }

    fun validateKey(
        rawKey: String,
        activatedAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): LicenseStatus {
        val normalized = normalizeKey(rawKey)
        if (normalized.isBlank()) {
            return LicenseStatus(
                isValid = false,
                isExpired = false,
                errorMessage = "Please enter a valid license key."
            )
        }
        val duration = parseDuration(normalized)
            ?: return LicenseStatus(
                isValid = false,
                isExpired = false,
                key = normalized,
                errorMessage = "Invalid or tampered license key."
            )

        val safeActivated = if (activatedAtMs > 0L) activatedAtMs else nowMs
        val durationMs = duration.durationMs
        if (durationMs == null) {
            return LicenseStatus(
                isValid = true,
                isExpired = false,
                key = normalized,
                duration = duration,
                activatedAtMs = safeActivated,
                expiresAtMs = null,
                errorMessage = null
            )
        }

        val expiresAtMs = safeActivated + durationMs
        val expired = nowMs >= expiresAtMs
        return LicenseStatus(
            isValid = !expired,
            isExpired = expired,
            key = normalized,
            duration = duration,
            activatedAtMs = safeActivated,
            expiresAtMs = expiresAtMs,
            errorMessage = if (expired) {
                "License key (${duration.label}) has expired. Activate a new key."
            } else {
                null
            }
        )
    }

    private fun computeSignature(payload: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(HMAC_SECRET.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal(payload.toByteArray(StandardCharsets.UTF_8))
        return buildString(8) {
            for (i in 0 until 4) {
                append("%02X".format(digest[i].toInt() and 0xFF))
            }
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }
}
