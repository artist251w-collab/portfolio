package com.familyhelper.owner

import android.content.Context
import android.util.Base64
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object LocationOwnerCrypto {
    fun open(c: Context, family: String, kind: String, id: String, nonce: String, ciphertext: String): JSONObject {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: error("Sign in to view the location.")
        val hex = OwnerCrypto.getKey(c, uid, family) ?: error("Family key not available on this owner phone.")
        require(hex.matches(Regex("[a-f0-9]{64}")))
        val iv = Base64.decode(nonce, Base64.NO_WRAP); require(iv.size == 12)
        val key = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD("$family|$kind|$id".toByteArray(Charsets.UTF_8))
        return JSONObject(String(cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP)), Charsets.UTF_8))
    }
}
