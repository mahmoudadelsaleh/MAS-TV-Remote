package com.mahmoudadel.masmirror.phone

import android.content.Context
import android.provider.Settings
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * The device code shown in About: the same derivation and the same 13 base32 characters as
 * SatLive and Mas Browser, so one activator can recognise this device for every app.
 */
object DeviceCode {

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private const val SALT = "satlivemas|v1|"

    fun of(context: Context): String {
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "0"
        val hash = MessageDigest.getInstance("SHA-256").digest((SALT + androidId).toByteArray())
        return base32(hash.copyOf(8)).chunked(4).joinToString("-")
    }

    private fun base32(bytes: ByteArray): String {
        val builder = StringBuilder()
        var buffer = 0
        var bits = 0
        for (value in bytes) {
            buffer = (buffer shl 8) or (value.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                builder.append(ALPHABET[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) builder.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return builder.toString()
    }
}
