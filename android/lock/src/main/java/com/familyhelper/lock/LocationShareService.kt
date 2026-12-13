package com.familyhelper.lock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.util.UUID

class LocationShareService : Service() {
    companion object {
        const val START = "com.familyhelper.lock.LOCATION_START"
        const val STOP = "com.familyhelper.lock.LOCATION_STOP"
        const val LOCATE = "com.familyhelper.lock.LOCATE_NOW"
        @Volatile var active = false
        @Volatile var starting = false
        @Volatile var currentEpoch = ""
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private var epoch = ""
    private val processing = mutableSetOf<String>()
    private var locateListener: com.google.firebase.firestore.ListenerRegistration? = null
    private val client by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val fix = result.lastLocation ?: return
            if (!canShare()) { stopSelf(); return }
            LocationData.addLocal(this@LocationShareService, fix, "sharing")
            scope.launch { try { LocationData.ping(this@LocationShareService, fix, epoch, "sharing") } catch (_: Exception) { } }
        }
    }
    private val checkVisibility = object : Runnable {
        override fun run() { if (!canShare()) stopSelf() else handler.postDelayed(this, 3000) }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { withdraw(); return START_NOT_STICKY }
        if (intent?.action == LOCATE) {
            val id = intent.getStringExtra("requestId")
            if (id != null && active && canShare()) locate(id)
            return START_NOT_STICKY
        }
        if (intent?.action != START || active || starting) { if (!active && !starting) stopSelf(); return START_NOT_STICKY }
        epoch = intent.getStringExtra("epoch") ?: ""
        val prefs = LockPolicy.prefs(this)
        if (!prefs.getBoolean("locationConsent", false) || epoch != prefs.getString("locationEpoch", "") || !LocationData.permission(this)) { stopSelf(); return START_NOT_STICKY }
        starting = true
        sendBroadcast(Intent(LocationData.CHANGED).setPackage(packageName))
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(LocationData.CHANNEL, "Visible location sharing", NotificationManager.IMPORTANCE_LOW))
            if (!notificationVisible()) { stopSelf(); return START_NOT_STICKY }
            startForeground(3301, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        scope.launch {
            try {
                // Publish the active epoch before allowing the server to accept encrypted pings.
                withTimeout(15000) { LocationData.status(this@LocationShareService, true, epoch) }
                if (!LockPolicy.prefs(this@LocationShareService).getBoolean("locationConsent", false) || epoch != LockPolicy.prefs(this@LocationShareService).getString("locationEpoch", "")) { stopSelf(); return@launch }
                starting = false; active = true; currentEpoch = epoch
                sendBroadcast(Intent(LocationData.CHANGED).setPackage(packageName))
                val request = LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 180_000).setMinUpdateIntervalMillis(120_000).build()
                client.requestLocationUpdates(request, callback, Looper.getMainLooper()).await()
                locateListener = FirebaseFirestore.getInstance().collection("families/${LockPolicy.family(this@LocationShareService)}/locateRequests").whereEqualTo("state", "queued").limit(20).addSnapshotListener { snap, _ -> snap?.documents?.forEach { LocateWorker.enqueue(this@LocationShareService, it.id) } }
                handler.post(checkVisibility)
                while (active && canShare()) {
                    try { LocationData.status(this@LocationShareService, true, epoch); LocationData.ping(this@LocationShareService, null, epoch, "battery") } catch (_: Exception) { }
                    delay(180_000)
                }
            } catch (_: Exception) { stopSelf() }
        }
        return START_NOT_STICKY
    }
    private fun notificationVisible(): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        return NotificationManagerCompat.from(this).areNotificationsEnabled() && (nm.getNotificationChannel(LocationData.CHANNEL)?.importance ?: NotificationManager.IMPORTANCE_NONE) >= NotificationManager.IMPORTANCE_LOW
    }
    private fun canShare() = active && LockPolicy.owner(this) && LockPolicy.prefs(this).getBoolean("ready", false) && LockPolicy.prefs(this).getBoolean("locationConsent", false) && epoch == LockPolicy.prefs(this).getString("locationEpoch", "") && LocationData.permission(this) && getSystemService(android.location.LocationManager::class.java).isLocationEnabled && notificationVisible()
    private fun notification(): Notification {
        val who = LockPolicy.prefs(this).getString("manager", "Your family member") ?: "Your family member"
        val open = PendingIntent.getActivity(this, 3301, Intent(this, LockActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 3302, Intent(this, LocationShareService::class.java).setAction(STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, LocationData.CHANNEL).setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentTitle("Family Helper: location sharing is on")
            .setContentText("Sharing with $who · tap to view history").setContentIntent(open).setOngoing(true).addAction(0, "Stop sharing", stop).build()
    }
    private fun locate(id: String) {
        if (!id.matches(Regex("[a-zA-Z0-9]{20}")) || !processing.add(id)) return
        val family = LockPolicy.family(this); val ref = FirebaseFirestore.getInstance().document("families/$family/locateRequests/$id")
        scope.launch {
            try {
                val doc = ref.get(com.google.firebase.firestore.Source.SERVER).await()
                if (doc.getString("state") != "queued") return@launch
                if ((doc.getTimestamp("expiresAt")?.toDate()?.time ?: 0L) <= System.currentTimeMillis()) { ref.update(mapOf("state" to "expired", "detail" to "Locate request expired.", "finishedAt" to FieldValue.serverTimestamp())).await(); return@launch }
                if (!canShare() || doc.getString("epoch") != epoch) { ref.update(mapOf("state" to "declined", "detail" to "Location sharing is off or consent changed.", "finishedAt" to FieldValue.serverTimestamp())).await(); return@launch }
                val notify = NotificationCompat.Builder(this@LocationShareService, LocationData.CHANNEL).setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentTitle("Location requested by family")
                    .setContentText("Location sharing is active. Open Family Helper to stop sharing.").setContentIntent(PendingIntent.getActivity(this@LocationShareService, id.hashCode(), Intent(this@LocationShareService, LockActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build()
                try { NotificationManagerCompat.from(this@LocationShareService).notify(id.hashCode(), notify) } catch (_: SecurityException) { }
                val token = CancellationTokenSource()
                val fix = try { withTimeout(20000) { client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, token.token).await() } } finally { token.cancel() }
                if (!canShare() || doc.getString("epoch") != epoch) { ref.update(mapOf("state" to "declined", "detail" to "Sharing stopped before the fix.", "finishedAt" to FieldValue.serverTimestamp())).await(); return@launch }
                if (fix == null) { ref.update(mapOf("state" to "failed", "detail" to "A location fix was unavailable.", "finishedAt" to FieldValue.serverTimestamp())).await(); return@launch }
                LocationData.addLocal(this@LocationShareService, fix, "find request")
                LocationData.ping(this@LocationShareService, fix, epoch, "find")
                ref.update(mapOf("state" to "completed", "detail" to "Encrypted location sent.", "finishedAt" to FieldValue.serverTimestamp())).await()
            } catch (_: Exception) {
                ref.update(mapOf("state" to "failed", "detail" to "Could not get or send a fresh location.", "finishedAt" to FieldValue.serverTimestamp()))
            } finally { processing.remove(id) }
        }
    }
    private fun withdraw() {
        val next = UUID.randomUUID().toString()
        LockPolicy.prefs(this).edit().putBoolean("locationConsent", false).putString("locationEpoch", next).apply()
        LocationData.statusAsync(this, false, next)
        stopSelf()
    }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null); locateListener?.remove()
        try { client.removeLocationUpdates(callback) } catch (_: Exception) { }
        active = false; starting = false; currentEpoch = ""
        val p = LockPolicy.prefs(this)
        // Do not publish a stale session's state over a newer session.
        if (epoch.isNotEmpty() && epoch == p.getString("locationEpoch", "")) LocationData.statusAsync(this, false, epoch)
        sendBroadcast(Intent(LocationData.CHANGED).setPackage(packageName))
        scope.cancel(); super.onDestroy()
    }
}
