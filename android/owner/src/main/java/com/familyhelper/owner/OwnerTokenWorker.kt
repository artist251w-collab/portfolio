package com.familyhelper.owner

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.tasks.await

class OwnerTokenWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return Result.success()
        return try {
            val token = FirebaseMessaging.getInstance().token.await()
            val families = FirebaseFirestore.getInstance().collection("families").whereEqualTo("ownerUid", uid).get().await()
            for (family in families.documents) FirebaseFunctions.getInstance().getHttpsCallable("registerOwner").call(mapOf("familyId" to family.id, "token" to token)).await()
            Result.success()
        } catch (_: Exception) { Result.retry() }
    }
    companion object {
        fun enqueue(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork("owner-token", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<OwnerTokenWorker>().build())
    }
}
