package com.familyhelper.lock

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.firebase.messaging.FirebaseMessagingService
import kotlinx.coroutines.tasks.await
import com.google.firebase.messaging.RemoteMessage

class PolicyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try { LockPolicy.sync(applicationContext); Assist.publishStatus(applicationContext); Assist.enqueuePending(applicationContext); LostPhone.publishConsent(applicationContext); LostPhone.enqueue(applicationContext); ScreenShare.publishConsent(applicationContext); try { LockPolicy.publishCatalog(applicationContext) } catch (_: Exception) { }; stopStaleSessions(); Result.success() } catch (_: Exception) { Result.retry() }
    /** If the server says no session is live, a capture that lost its connection must not linger. */
    private suspend fun stopStaleSessions() {
        val family = LockPolicy.family(applicationContext)
        if (family.isBlank() || !ScreenShare.active) return
        val live = FirebaseFirestore.getInstance().document("families/$family/screenSession/current").get(Source.SERVER).await()
        if (live.getBoolean("active") != true || live.getString("sessionId") != ScreenShare.sessionId) ScreenShare.requestStop(applicationContext)
    }
    companion object {
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<PolicyWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork("app-lock-sync", ExistingWorkPolicy.REPLACE, request)
        }
    }
}
class LockMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["familyId"] != LockPolicy.family(this)) return
        if (message.data["kind"] == "lock-policy") PolicyWorker.enqueue(this)
        if (message.data["kind"] == "remote-assist") message.data["commandId"]?.let { Assist.enqueue(this, it) }
        if (message.data["kind"] == "lost-phone-request") LostPhone.enqueue(this)
        if (message.data["kind"] == "locate-request") message.data["requestId"]?.let { LocateWorker.enqueue(this, it) }
        if (message.data["kind"] == "screen-session") PolicyWorker.enqueue(this)
    }
    override fun onNewToken(token: String) { PolicyWorker.enqueue(this) }
}
