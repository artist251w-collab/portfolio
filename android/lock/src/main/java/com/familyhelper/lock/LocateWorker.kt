package com.familyhelper.lock

import android.content.Context
import android.content.Intent
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

class LocateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("requestId") ?: return Result.failure()
        val family = LockPolicy.family(applicationContext); if (family.isBlank()) return Result.success()
        val ref = FirebaseFirestore.getInstance().document("families/$family/locateRequests/$id")
        return try {
            val doc = ref.get(Source.SERVER).await()
            if (doc.getString("state") != "queued") return Result.success()
            if ((doc.getTimestamp("expiresAt")?.toDate()?.time ?: 0L) <= System.currentTimeMillis()) {
                ref.update(mapOf("state" to "expired", "detail" to "Locate request expired.", "finishedAt" to FieldValue.serverTimestamp())).await()
            } else if (!LocationShareService.active || !LockPolicy.prefs(applicationContext).getBoolean("locationConsent", false) || doc.getString("epoch") != LocationShareService.currentEpoch) {
                ref.update(mapOf("state" to "declined", "detail" to "Visible location sharing is not active.", "finishedAt" to FieldValue.serverTimestamp())).await()
            } else {
                try { applicationContext.startService(Intent(applicationContext, LocationShareService::class.java).setAction(LocationShareService.LOCATE).putExtra("requestId", id)) }
                catch (_: Exception) { ref.update(mapOf("state" to "failed", "detail" to "Android could not deliver the locate request.", "finishedAt" to FieldValue.serverTimestamp())).await() }
            }
            Result.success()
        } catch (_: Exception) { Result.retry() }
    }
    companion object {
        fun enqueue(context: Context, id: String) {
            if (!id.matches(Regex("[a-zA-Z0-9]{20}"))) return
            val req = OneTimeWorkRequestBuilder<LocateWorker>().setInputData(Data.Builder().putString("requestId", id).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork("locate-$id", ExistingWorkPolicy.KEEP, req)
        }
    }
}
