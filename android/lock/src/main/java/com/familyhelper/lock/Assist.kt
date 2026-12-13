package com.familyhelper.lock

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

object Assist {
    const val CHANGED = "com.familyhelper.lock.ASSIST_CHANGED"
    const val CHANNEL = "remote-assist-events"
    fun enabled(c: Context) = LockPolicy.prefs(c).getBoolean("remoteAssistConsent", false) && LockPolicy.prefs(c).getBoolean("ready", false) && LockPolicy.owner(c)
    fun authorizedFor(c: Context, doc: DocumentSnapshot): Boolean = enabled(c) && doc.getString("consentEpoch") == LockPolicy.prefs(c).getString("assistEpoch", "") && !doc.getString("consentEpoch").isNullOrEmpty()
    fun notificationsReady(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Visible remote assistance", NotificationManager.IMPORTANCE_HIGH).apply { description = "Requests and ringing initiated by your family member" })
        return NotificationManagerCompat.from(c).areNotificationsEnabled() && (nm.getNotificationChannel(CHANNEL)?.importance ?: NotificationManager.IMPORTANCE_NONE) >= NotificationManager.IMPORTANCE_LOW
    }
    fun command(c: Context, id: String) = FirebaseFirestore.getInstance().document("families/${LockPolicy.family(c)}/assistCommands/$id")
    fun enqueue(c: Context, id: String) {
        if (!id.matches(Regex("[a-zA-Z0-9]{20}"))) return
        val req = OneTimeWorkRequestBuilder<AssistWorker>().setInputData(Data.Builder().putString("commandId", id).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("assist-$id", ExistingWorkPolicy.KEEP, req)
    }
    fun scheduleExpiry(c: Context, id: String) {
        val request = OneTimeWorkRequestBuilder<AssistExpiryWorker>().setInputData(Data.Builder().putString("commandId", id).build()).setInitialDelay(135, TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork("assist-expire-$id", ExistingWorkPolicy.KEEP, request)
    }
    suspend fun enqueuePending(c: Context) {
        val f = LockPolicy.family(c); if (f.isBlank() || !LockPolicy.prefs(c).getBoolean("ready", false)) return
        try {
            val docs = FirebaseFirestore.getInstance().collection("families/$f/assistCommands").whereEqualTo("state", "queued").limit(30).get(Source.SERVER).await()
            docs.documents.forEach { enqueue(c, it.id) }
        } catch (_: Exception) { }
    }
    suspend fun publishStatus(c: Context) {
        val family = LockPolicy.family(c); if (family.isBlank() || !LockPolicy.prefs(c).getBoolean("ready", false)) return
        val data = mapOf("enabled" to enabled(c), "deviceLocked" to c.getSystemService(KeyguardManager::class.java).isDeviceLocked, "ringing" to AssistRingService.ringing, "epoch" to (LockPolicy.prefs(c).getString("assistEpoch", "") ?: ""), "updatedAt" to FieldValue.serverTimestamp())
        FirebaseFirestore.getInstance().document("families/$family/assistStatus/current").set(data).await()
    }
    fun publishStatusAsync(c: Context) {
        val family = LockPolicy.family(c); if (family.isBlank() || !LockPolicy.prefs(c).getBoolean("ready", false)) return
        val data = mapOf("enabled" to enabled(c), "deviceLocked" to c.getSystemService(KeyguardManager::class.java).isDeviceLocked, "ringing" to AssistRingService.ringing, "epoch" to (LockPolicy.prefs(c).getString("assistEpoch", "") ?: ""), "updatedAt" to FieldValue.serverTimestamp())
        FirebaseFirestore.getInstance().document("families/$family/assistStatus/current").set(data)
        c.sendBroadcast(Intent(CHANGED).setPackage(c.packageName))
    }
    suspend fun claim(c: Context, id: String): String? {
        val ref = command(c, id)
        val eligible = enabled(c) && notificationsReady(c)
        return FirebaseFirestore.getInstance().runTransaction { tx ->
            val d = tx.get(ref); if (!d.exists() || d.getString("state") != "queued") return@runTransaction null
            val expiry = d.getTimestamp("expiresAt")?.toDate()?.time ?: 0L
            if (!eligible || !authorizedFor(c, d)) { tx.update(ref, mapOf("state" to "declined", "finishedAt" to FieldValue.serverTimestamp(), "detail" to "Remote assistance or visible notifications are disabled on the phone.")); return@runTransaction null }
            if (expiry <= System.currentTimeMillis()) { tx.update(ref, mapOf("state" to "expired", "finishedAt" to FieldValue.serverTimestamp(), "detail" to "The request expired before delivery.")); return@runTransaction null }
            tx.update(ref, mapOf("state" to "claimed", "claimedAt" to FieldValue.serverTimestamp()))
            d.getString("kind")
        }.await()
    }
    suspend fun begin(c: Context, id: String): DocumentSnapshot? {
        if (!enabled(c) || !notificationsReady(c)) { finish(c, id, "declined", "Remote assistance or visible notifications were disabled."); return null }
        val ref = command(c, id)
        return FirebaseFirestore.getInstance().runTransaction { tx ->
            val d = tx.get(ref)
            if (d.getString("state") != "claimed") return@runTransaction null
            if (!authorizedFor(c, d)) {
                tx.update(ref, mapOf("state" to "declined", "finishedAt" to FieldValue.serverTimestamp(), "detail" to "Remote assistance consent changed.")); return@runTransaction null
            }
            if (d.getString("kind") in listOf("open_app", "open_link")) {
                val policy = tx.get(FirebaseFirestore.getInstance().document("families/${LockPolicy.family(c)}/appLock/policy"))
                val allowed = policy.get("approved") as? List<*> ?: emptyList<Any>()
                val selected = d.getString("appId")
                if (selected != "phone" && !allowed.contains(selected)) {
                    tx.update(ref, mapOf("state" to "declined", "finishedAt" to FieldValue.serverTimestamp(), "detail" to "The app is no longer approved.")); return@runTransaction null
                }
            }
            if ((d.getTimestamp("expiresAt")?.toDate()?.time ?: 0L) <= System.currentTimeMillis()) {
                tx.update(ref, mapOf("state" to "expired", "finishedAt" to FieldValue.serverTimestamp(), "detail" to "The request expired before execution.")); return@runTransaction null
            }
            tx.update(ref, mapOf("state" to "executing", "startedAt" to FieldValue.serverTimestamp())); d
        }.await()
    }
    suspend fun finish(c: Context, id: String, state: String, detail: String) {
        command(c, id).update(mapOf("state" to state, "finishedAt" to FieldValue.serverTimestamp(), "detail" to detail.take(300))).await()
    }
    fun finishAsync(c: Context, id: String, state: String, detail: String) {
        command(c, id).update(mapOf("state" to state, "finishedAt" to FieldValue.serverTimestamp(), "detail" to detail.take(300)))
    }
    fun displayName(kind: String) = when (kind) { "open_app" -> "open an approved app"; "open_link" -> "open a link"; "ring" -> "ring the phone"; "lock" -> "lock the screen"; "unlock" -> "request unlock"; else -> "send a request" }
    fun notice(c: Context, id: String, kind: String) {
        val who = LockPolicy.prefs(c).getString("manager", "Your family member") ?: "Your family member"
        val intent = Intent(c, AssistNoticeActivity::class.java).putExtra("commandId", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(c, id.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Family Helper request")
            .setContentText("$who requested to ${displayName(kind)}. Tap to view.").setContentIntent(pending).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build()
        try { NotificationManagerCompat.from(c).notify(id.hashCode(), n) } catch (_: SecurityException) { }
        try { ContextCompat.startActivity(c, intent, null) } catch (_: Exception) { /* Tap notification if Android blocks background starts. */ }
    }
    fun approvedIntent(c: Context, id: String): Intent? {
        val label = if (id.startsWith("pkg:")) id.removePrefix("pkg:") else id.replaceFirstChar { it.uppercase() }
        return LockPolicy.intents(c).firstOrNull { it.first == label }?.second
    }
}
class AssistWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("commandId") ?: return Result.failure()
        return try {
            val kind = Assist.claim(applicationContext, id) ?: return Result.success()
            if (!Assist.enabled(applicationContext) || !Assist.notificationsReady(applicationContext)) { Assist.finish(applicationContext, id, "declined", "Remote assistance was disabled."); return Result.success() }
            Assist.scheduleExpiry(applicationContext, id)
            if (kind == "ring") {
                try { ContextCompat.startForegroundService(applicationContext, Intent(applicationContext, AssistRingService::class.java).setAction(AssistRingService.START).putExtra("commandId", id)) }
                catch (_: Exception) { Assist.finish(applicationContext, id, "failed", "Android did not allow the foreground ring service to start.") }
            } else Assist.notice(applicationContext, id, kind)
            Result.success()
        } catch (_: Exception) { Result.retry() }
    }
}

// Mark a claimed-but-never-opened notice as expired. An interrupted executing action remains unknown.
class AssistExpiryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("commandId") ?: return Result.failure()
        return try {
            val ref = Assist.command(applicationContext, id)
            FirebaseFirestore.getInstance().runTransaction { tx ->
                val doc = tx.get(ref)
                val expiry = doc.getTimestamp("expiresAt")?.toDate()?.time ?: 0L
                if (doc.getString("state") == "claimed" && expiry <= System.currentTimeMillis()) tx.update(ref, mapOf("state" to "expired", "finishedAt" to FieldValue.serverTimestamp(), "detail" to "The notice was not opened before the request expired."))
            }.await()
            Result.success()
        } catch (_: Exception) { Result.retry() }
    }
}
