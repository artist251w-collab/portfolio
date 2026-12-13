package com.familyhelper.lock

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import java.util.UUID

/** Separate, revocable permission. Does not change Phase 1 policy or Phase 2 commands. */
object LostPhone {
    const val CHANNEL = "lost-phone-visible"
    const val NOTICE = 4401
    const val CHANGED = "com.familyhelper.lock.LOST_CHANGED"
    fun enabled(c: Context): Boolean = LockPolicy.owner(c) && LockPolicy.prefs(c).getBoolean("ready", false) && LockPolicy.prefs(c).getBoolean("lostConsent", false)
    fun notificationsReady(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Lost phone requests", NotificationManager.IMPORTANCE_HIGH))
        return NotificationManagerCompat.from(c).areNotificationsEnabled() && (nm.getNotificationChannel(CHANNEL)?.importance ?: NotificationManager.IMPORTANCE_NONE) >= NotificationManager.IMPORTANCE_LOW
    }
    fun publishConsent(c: Context) {
        val family = LockPolicy.family(c); if (family.isBlank()) return
        FirebaseFirestore.getInstance().document("families/$family/lostConsent/current").set(mapOf("enabled" to enabled(c), "epoch" to (LockPolicy.prefs(c).getString("lostEpoch", "") ?: ""), "updatedAt" to FieldValue.serverTimestamp()))
        c.sendBroadcast(Intent(CHANGED).setPackage(c.packageName))
    }
    @Synchronized fun enable(c: Context): Boolean {
        val saved = LockPolicy.prefs(c).edit().putBoolean("lostConsent", true).putString("lostEpoch", UUID.randomUUID().toString()).commit()
        if (!saved) {
            LockPolicy.prefs(c).edit().putBoolean("lostConsent", false).apply()
            publishConsent(c)
            return false
        }
        publishConsent(c)
        return true
    }
    @Synchronized fun disable(c: Context): String {
        val saved = LockPolicy.prefs(c).edit().putBoolean("lostConsent", false).putString("lostEpoch", UUID.randomUUID().toString()).commit()
        val result = restore(c)
        publishConsent(c); enqueue(c)
        return if (saved) result else "Could not save revocation reliably. Check phone storage and try again. $result"
    }
    /** Restore only the info installed by this feature; never overwrite another admin change. */
    @Synchronized fun restore(c: Context): String {
        val p = LockPolicy.prefs(c)
        if (!p.getBoolean("lostSavedInfo", false)) { NotificationManagerCompat.from(c).cancel(NOTICE); return "No lost message is installed." }
        return try {
            check(LockPolicy.owner(c)) { "This app is no longer the Device Owner." }
            val dpm = c.getSystemService(DevicePolicyManager::class.java)
            val current = dpm.getDeviceOwnerLockScreenInfo()?.toString()
            val installed = p.getString("lostInstalledInfo", null)
            if (installed != null && current == installed) {
                val previous: String? = if (p.getBoolean("lostPreviousWasNull", true)) null else p.getString("lostPreviousInfo", "")
                dpm.setDeviceOwnerLockScreenInfo(LockPolicy.admin(c), previous)
            }
            p.edit().remove("lostSavedInfo").remove("lostPreviousWasNull").remove("lostPreviousInfo").remove("lostInstalledInfo").remove("lostAppliedId").commit()
            NotificationManagerCompat.from(c).cancel(NOTICE)
            "Lost message cleared or replaced by another administrator. Unlock normally."
        } catch (_: Exception) { "Could not clear the lost message yet; try again on the phone." }
    }
    @Synchronized fun apply(c: Context, epoch: String, id: String, contact: String): Pair<Boolean, String> {
        val p = LockPolicy.prefs(c)
        if (!enabled(c) || p.getString("lostEpoch", "") != epoch || !notificationsReady(c)) {
            val cleared = restore(c)
            return false to "Lost-phone permission, session or notifications are unavailable. $cleared"
        }
        if (!id.matches(Regex("[a-f0-9]{32}")) || !contact.matches(Regex("[+0-9 ()-]{3,30}")) || contact.count(Char::isDigit) < 3) return false to "Invalid lost-phone request."
        if (p.getString("lostAppliedId", "") == id) return true to "Lock and visible message were requested earlier."
        if (p.getString("lostAttemptId", "") == id) {
            val cleared = restore(c)
            return false to "A previous attempt was interrupted or failed; it will not automatically relock. $cleared"
        }
        return try {
            val dpm = c.getSystemService(DevicePolicyManager::class.java)
            if (!p.getBoolean("lostSavedInfo", false)) {
                val previous = dpm.getDeviceOwnerLockScreenInfo()?.toString()
                check(p.edit().putBoolean("lostSavedInfo", true).putBoolean("lostPreviousWasNull", previous == null).putString("lostPreviousInfo", previous ?: "").commit())
            }
            val message = "This phone is lost. Contact $contact."
            // Record the attempt before side effects. A crash must not cause repeated lockNow calls.
            check(p.edit().putString("lostInstalledInfo", message).putString("lostAttemptId", id).commit())
            val open = PendingIntent.getActivity(c, NOTICE, Intent(c, LockActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notice = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle("Family Helper: phone marked lost")
                .setContentText("The owner requested a lock and contact message. Open Family Helper to revoke this permission.").setOngoing(true).setContentIntent(open).build()
            NotificationManagerCompat.from(c).notify(NOTICE, notice)
            dpm.setDeviceOwnerLockScreenInfo(LockPolicy.admin(c), message)
            dpm.lockNow()
            check(p.edit().putString("lostAppliedId", id).remove("lostAttemptId").commit())
            c.sendBroadcast(Intent(CHANGED).setPackage(c.packageName))
            true to "Android accepted the lock and contact-message request. Display and lock depend on the device."
        } catch (_: Exception) {
            restore(c)
            false to "Android could not apply the lost-phone request."
        }
    }
    fun enqueue(c: Context) {
        val request = OneTimeWorkRequestBuilder<LostPhoneWorker>().build()
        WorkManager.getInstance(c).enqueueUniqueWork("lost-phone-sync", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}

class LostPhoneWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext; val family = LockPolicy.family(c)
        if (family.isBlank() || !LockPolicy.prefs(c).getBoolean("ready", false)) return Result.success()
        return try {
            val db = FirebaseFirestore.getInstance()
            val state = db.document("families/$family/lostMode/current").get(Source.SERVER).await()
            if (!state.exists()) return Result.success()
            val id = state.getString("requestId") ?: return Result.success()
            if (!id.matches(Regex("[a-f0-9]{32}"))) return Result.success()
            val requested = state.getBoolean("requested") == true
            val outcome = if (requested) LostPhone.apply(c, state.getString("epoch") ?: "", id, state.getString("contact") ?: "")
                else false to LostPhone.restore(c)
            db.document("families/$family/lostApplied/current").set(mapOf("requestId" to id, "applied" to outcome.first, "detail" to outcome.second, "updatedAt" to FieldValue.serverTimestamp())).await()
            c.sendBroadcast(Intent(LostPhone.CHANGED).setPackage(c.packageName))
            Result.success()
        } catch (_: Exception) { Result.retry() }
    }
}
