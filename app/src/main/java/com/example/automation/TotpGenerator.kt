package com.example.automation

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object TotpGenerator {

    private const val PERIOD_SECONDS = 30L
    private const val DIGITS = 6

    fun sanitizeSecret(raw: String): String {
        return raw.uppercase().filter { it in 'A'..'Z' || it in '2'..'7' }
    }

    fun isValidBase32Secret(raw: String): Boolean {
        val clean = sanitizeSecret(raw)
        return clean.length >= 16 && decodeBase32(clean).isNotEmpty()
    }

    fun secondsRemainingInWindow(nowMillis: Long = System.currentTimeMillis()): Long {
        val epochSec = nowMillis / 1000L
        return PERIOD_SECONDS - (epochSec % PERIOD_SECONDS)
    }

    fun generateTotp(rawSecret: String, nowMillis: Long = System.currentTimeMillis()): String {
        val keyBytes = decodeBase32(sanitizeSecret(rawSecret))
        require(keyBytes.isNotEmpty()) { "Invalid Base32 2FA secret key" }

        var counter = (nowMillis / 1000L) / PERIOD_SECONDS
        val data = ByteArray(8)
        for (i in 7 downTo 0) {
            data[i] = (counter and 0xFFL).toByte()
            counter = counter ushr 8
        }

        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA1"))
        val hash = mac.doFinal(data)

        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)

        var mod = 1
        repeat(DIGITS) { mod *= 10 }
        val otp = binary % mod
        return otp.toString().padStart(DIGITS, '0')
    }

    fun decodeBase32(base32: String): ByteArray {
        if (base32.isEmpty()) return ByteArray(0)
        val out = ByteArray((base32.length * 5) / 8)
        var buffer = 0
        var bitsLeft = 0
        var outIndex = 0
        for (ch in base32) {
            val val5 = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in '2'..'7' -> 26 + (ch - '2')
                else -> continue
            }
            buffer = (buffer shl 5) or val5
            bitsLeft += 5
            if (bitsLeft >= 8) {
                if (outIndex < out.size) {
                    out[outIndex++] = ((buffer shr (bitsLeft - 8)) and 0xFF).toByte()
                }
                bitsLeft -= 8
            }
        }
        return if (outIndex == out.size) out else out.copyOf(outIndex)
    }
}
