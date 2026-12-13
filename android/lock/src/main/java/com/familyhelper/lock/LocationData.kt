package com.familyhelper.lock

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.core.app.NotificationManagerCompat
import android.location.Location
import android.os.BatteryManager
import android.util.Base64
import androidx.core.content.ContextCompat
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object LocationData {
    const val CHANGED = "com.familyhelper.lock.LOCATION_CHANGED"
    const val CHANNEL = "location-sharing"
    fun notificationsReady(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Visible location sharing", NotificationManager.IMPORTANCE_LOW))
        return NotificationManagerCompat.from(c).areNotificationsEnabled() && (nm.getNotificationChannel(CHANNEL)?.importance ?: NotificationManager.IMPORTANCE_NONE) >= NotificationManager.IMPORTANCE_LOW
    }
    fun permission(c: Context) = ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    fun battery(c: Context): Int {
        val value = c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (value in 0..100) value else -1 // Unsupported/unknown is not an empty battery.
    }
    private fun key(c: Context): ByteArray {
        val hex = LockPolicy.prefs(c).getString("key", "") ?: ""
        require(hex.matches(Regex("[a-f0-9]{64}")))
        return hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
    fun seal(c: Context, kind: String, id: String, payload: JSONObject): Pair<String, String> {
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key(c), "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD("${LockPolicy.family(c)}|$kind|$id".toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(nonce, Base64.NO_WRAP) to Base64.encodeToString(cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }
    fun payload(c: Context, location: Location?, source: String): JSONObject {
        val json = JSONObject().put("source", source).put("battery", battery(c)).put("recordedAt", System.currentTimeMillis())
        if (location != null && location.latitude in -90.0..90.0 && location.longitude in -180.0..180.0) {
            json.put("latitude", location.latitude).put("longitude", location.longitude).put("accuracy", location.accuracy.toDouble()).put("fixTime", location.time)
        }
        return json
    }
    @Synchronized fun addLocal(c: Context, location: Location, source: String) {
        val prefs = LockPolicy.prefs(c); val now = System.currentTimeMillis()
        val previous = try { JSONArray(prefs.getString("locationHistory", "[]")) } catch (_: Exception) { JSONArray() }
        val filtered = mutableListOf<JSONObject>()
        for (i in 0 until previous.length()) previous.optJSONObject(i)?.let { if (it.optLong("fixTime") >= now - 24 * 60 * 60 * 1000L) filtered.add(it) }
        filtered.add(payload(c, location, source))
        prefs.edit().putString("locationHistory", JSONArray(filtered.takeLast(500)).toString()).apply()
    }
    suspend fun ping(c: Context, location: Location?, epoch: String, source: String) {
        val family = LockPolicy.family(c)
        val ref = FirebaseFirestore.getInstance().collection("families/$family/locationPings").document()
        val (nonce, ciphertext) = seal(c, "location", ref.id, payload(c, location, source))
        FirebaseFunctions.getInstance().getHttpsCallable("submitLocationPing").call(mapOf("familyId" to family, "pingId" to ref.id, "nonce" to nonce, "ciphertext" to ciphertext, "epoch" to epoch)).await()
    }
    suspend fun status(c: Context, enabled: Boolean, epoch: String) {
        val family = LockPolicy.family(c); if (family.isBlank()) return
        FirebaseFirestore.getInstance().document("families/$family/locationStatus/current").set(mapOf("enabled" to enabled, "epoch" to epoch, "lastSeen" to FieldValue.serverTimestamp())).await()
        c.sendBroadcast(android.content.Intent(CHANGED).setPackage(c.packageName))
    }
    fun statusAsync(c: Context, enabled: Boolean, epoch: String) {
        val family = LockPolicy.family(c); if (family.isBlank()) return
        FirebaseFirestore.getInstance().document("families/$family/locationStatus/current").set(mapOf("enabled" to enabled, "epoch" to epoch, "lastSeen" to FieldValue.serverTimestamp()))
        c.sendBroadcast(android.content.Intent(CHANGED).setPackage(c.packageName))
    }
}
