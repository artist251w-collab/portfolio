package com.familyphoneguard.elder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.tasks.await

class AdminReceiver : DeviceAdminReceiver()
object Guard {
    fun prefs(c: Context) = c.getSharedPreferences("guard", Context.MODE_PRIVATE)
    fun family(c: Context) = prefs(c).getString("family", "") ?: ""
    fun db() = FirebaseFirestore.getInstance()
    fun event(c: Context, type: String, message: String, extra: Map<String, Any> = emptyMap()) {
        val f = family(c); if (f.isBlank() || FirebaseAuth.getInstance().currentUser == null) return
        db().collection("families").document(f).collection("events").add(mapOf("type" to type, "message" to message, "createdAt" to FieldValue.serverTimestamp()) + extra)
    }
    suspend fun heartbeat(c: Context) {
        val f = family(c); if (f.isBlank() || FirebaseAuth.getInstance().currentUser == null) return
        val battery = c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0,100)
        val token = FirebaseMessaging.getInstance().token.await()
        db().document("families/$f/status/current").set(mapOf("battery" to battery, "lastActive" to FieldValue.serverTimestamp(), "online" to true, "deviceToken" to token)).await()
    }
    // Atomically claim a queued command so a push and a foreground sync cannot execute it twice.
    fun processCommand(c: Context, id: String) {
        val f = family(c); if (f.isBlank()) return
        val ref = db().document("families/$f/commands/$id")
        db().runTransaction { tx ->
            val doc = tx.get(ref)
            if (!doc.exists() || doc.contains("completedAt")) null else {
                tx.update(ref, "completedAt", FieldValue.serverTimestamp())
                val created = doc.getTimestamp("createdAt")?.toDate()?.time ?: 0L
                if (System.currentTimeMillis() - created > 5 * 60_000L) null else doc.getString("type")
            }
        }.addOnSuccessListener { type ->
            when (type) {
                "lock" -> prefs(c).edit().putBoolean("locked", true).apply()
                "unlock" -> prefs(c).edit().putBoolean("locked", false).apply()
                "ring" -> ring(c)
            }
            if (type != null) c.sendBroadcast(android.content.Intent("com.familyphoneguard.REFRESH").setPackage(c.packageName))
        }
    }
    fun syncCommands(c: Context) {
        val f = family(c); if (f.isBlank()) return
        db().collection("families/$f/commands").get().addOnSuccessListener { docs ->
            docs.filter { !it.contains("completedAt") }.forEach { processCommand(c, it.id) }
        }
    }
    private fun ring(c: Context) {
        val audio = c.getSystemService(android.media.AudioManager::class.java)
        val previous = audio.getStreamVolume(android.media.AudioManager.STREAM_ALARM)
        val maximum = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_ALARM)
        var player: MediaPlayer? = null
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            audio.setStreamVolume(android.media.AudioManager.STREAM_ALARM, maximum, 0)
            val activePlayer = MediaPlayer().also { player = it }
            activePlayer.apply {
                setDataSource(c, uri)
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                isLooping = true; prepare(); start()
            }
            Handler(Looper.getMainLooper()).postDelayed({
                try { activePlayer.stop(); activePlayer.release() } catch (_: Exception) { }
                try { if (audio.getStreamVolume(android.media.AudioManager.STREAM_ALARM) == maximum) audio.setStreamVolume(android.media.AudioManager.STREAM_ALARM, previous, 0) } catch (_: Exception) { }
            }, 10000)
        } catch (_: Exception) {
            player?.release()
            try { if (audio.getStreamVolume(android.media.AudioManager.STREAM_ALARM) == maximum) audio.setStreamVolume(android.media.AudioManager.STREAM_ALARM, previous, 0) } catch (_: Exception) { }
        }
    }
}
class GuardMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["familyId"] == Guard.family(this)) message.data["commandId"]?.let { Guard.processCommand(this, it) }
    }
    override fun onNewToken(token: String) { super.onNewToken(token) }
}
class HeartbeatWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try { Guard.heartbeat(applicationContext); Guard.syncCommands(applicationContext); Result.success() } catch (_: Exception) { Result.retry() }
}
