package com.familyhelper.elder

import android.content.Context
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object Helper {
    fun prefs(context: Context) = EncryptedSharedPreferences.create(context, "family-helper-secure", MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(), EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    fun log(context: Context, text: String) {
        val p = prefs(context)
        val line = "${java.text.DateFormat.getDateTimeInstance().format(java.util.Date())}: $text"
        val prior = p.getString("log", "") ?: ""
        p.edit().putString("log", (line + "\n" + prior).take(12000)).apply()
    }
    fun decodeKey(hex: String): ByteArray {
        require(hex.matches(Regex("[a-fA-F0-9]{64}"))) { "The private key must be 64 hexadecimal characters." }
        return hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
    fun encrypt(key: ByteArray, plaintext: ByteArray, aad: String): Pair<String, String> {
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(nonce, Base64.NO_WRAP) to Base64.encodeToString(cipher.doFinal(plaintext), Base64.NO_WRAP)
    }
    fun decrypt(key: ByteArray, nonce: String, encrypted: String, aad: String): ByteArray {
        val iv = Base64.decode(nonce, Base64.NO_WRAP)
        require(iv.size == 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP))
    }
}
