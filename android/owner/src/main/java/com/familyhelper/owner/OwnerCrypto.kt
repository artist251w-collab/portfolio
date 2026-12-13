package com.familyhelper.owner

import android.content.Context
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object OwnerCrypto {
    private fun prefs(c: Context) = EncryptedSharedPreferences.create(c, "family-helper-owner-keys", MasterKey.Builder(c).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(), EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    fun createKey(c: Context, uid: String, family: String): String {
        val existing = getKey(c, uid, family); if (existing != null) return existing
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }
        prefs(c).edit().putString("$uid:$family", key).apply(); return key
    }
    fun getKey(c: Context, uid: String, family: String): String? = prefs(c).getString("$uid:$family", null)
    fun sealPin(pin: String, keyHex: String, family: String): Pair<String, String> {
        require(pin.matches(Regex("[0-9]{6}"))); require(keyHex.matches(Regex("[a-f0-9]{64}")))
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val spec = PBEKeySpec(pin.toCharArray(), salt, 120000, 256)
        val derived = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
        val plaintext = JSONObject().put("salt", Base64.encodeToString(salt, Base64.NO_WRAP)).put("hash", Base64.encodeToString(derived, Base64.NO_WRAP)).toString().toByteArray()
        val key = keyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD("$family|app-lock-pin|v1".toByteArray())
        return Base64.encodeToString(nonce, Base64.NO_WRAP) to Base64.encodeToString(cipher.doFinal(plaintext), Base64.NO_WRAP)
    }
}
