package com.mahmoudadel.masmirror.phone

import android.content.Context
import android.util.Base64
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.security.KeyFactory
import java.math.BigInteger

/** Pairing state: TV address, pinned TV public key, last quality choice. */
class Prefs(context: Context) {
    private val store = context.getSharedPreferences("masmirror", Context.MODE_PRIVATE)

    var host: String
        get() = store.getString("host", "") ?: ""
        set(value) = store.edit().putString("host", value).apply()

    var tvName: String
        get() = store.getString("tv_name", "") ?: ""
        set(value) = store.edit().putString("tv_name", value).apply()

    var paired: Boolean
        get() = store.getBoolean("paired", false)
        set(value) = store.edit().putBoolean("paired", value).apply()

    var quality: String
        get() = store.getString("quality", "P720") ?: "P720"
        set(value) = store.edit().putString("quality", value).apply()

    var auto: Boolean
        get() = store.getBoolean("auto", true)
        set(value) = store.edit().putBoolean("auto", value).apply()

    var audio: Boolean
        get() = store.getBoolean("audio", true)
        set(value) = store.edit().putBoolean("audio", value).apply()

    /** Fast mode (MJPEG): last PIN the TV gave us, JPEG quality and frame cap. */
    var mjpegPin: String
        get() = store.getString("mjpeg_pin", "") ?: ""
        set(value) = store.edit().putString("mjpeg_pin", value).apply()

    var mjpegQuality: Int
        get() = store.getInt("mjpeg_quality", 55)
        set(value) = store.edit().putInt("mjpeg_quality", value).apply()

    var mjpegFps: Int
        get() = store.getInt("mjpeg_fps", 10)
        set(value) = store.edit().putInt("mjpeg_fps", value).apply()

    var tvVoice: Boolean
        get() = store.getBoolean("tv_voice", true)
        set(value) = store.edit().putBoolean("tv_voice", value).apply()

    fun savePin(key: RSAPublicKey) {
        store.edit()
            .putString("pin_mod", Base64.encodeToString(key.modulus.toByteArray(), Base64.NO_WRAP))
            .putString("pin_exp", Base64.encodeToString(key.publicExponent.toByteArray(), Base64.NO_WRAP))
            .apply()
    }

    fun loadPin(): RSAPublicKey? {
        val mod = store.getString("pin_mod", null) ?: return null
        val exp = store.getString("pin_exp", null) ?: return null
        return try {
            val spec = RSAPublicKeySpec(
                BigInteger(Base64.decode(mod, Base64.NO_WRAP)),
                BigInteger(Base64.decode(exp, Base64.NO_WRAP))
            )
            KeyFactory.getInstance("RSA").generatePublic(spec) as RSAPublicKey
        } catch (t: Throwable) {
            null
        }
    }
}
