package com.familyhelper.elder

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ImageReader
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

class ShareService : Service() {
    companion object {
        const val START = "com.familyhelper.START"
        const val STOP = "com.familyhelper.STOP"
        const val CHANGED = "com.familyhelper.CHANGED"
        @Volatile var active = false
        @Volatile var currentSession = ""
    }
    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var commandListener: ListenerRegistration? = null
    private val seen = mutableSetOf<String>()
    private val requestNotifications = mutableSetOf<Int>()
    private var ringPlayer: MediaPlayer? = null
    private var ringPrevious: Int? = null
    private var ringMaximum: Int? = null
    private var ringStop: Runnable? = null
    private var family = ""
    private var key = byteArrayOf()
    private var session = ""
    @Volatile private var pendingFrame = false
    private var lastFrame = 0L
    private var lastLocationRequest = 0L
    @Volatile private var location: android.location.Location? = null
    private val db = FirebaseFirestore.getInstance()
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() { disconnect() }
    }
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { disconnect(); return START_NOT_STICKY }
        if (intent?.action != START || active) { if (!active) stopSelf(); return START_NOT_STICKY }
        try {
            val p = Helper.prefs(this)
            family = p.getString("family", "") ?: ""
            key = Helper.decodeKey(p.getString("key", "") ?: "")
            if (family.isEmpty() || !p.getBoolean("consent", false) || !NotificationManagerCompat.from(this).areNotificationsEnabled()) throw IllegalStateException("Consent or notifications unavailable")
            @Suppress("DEPRECATION") val captureData = intent.getParcelableExtra<Intent>("projection") ?: throw IllegalStateException("Missing capture approval")
            val code = intent.getIntExtra("result", Activity.RESULT_CANCELED)
            if (code != Activity.RESULT_OK) throw IllegalStateException("Capture was not approved")
            createChannels()
            if (!notificationsVisible()) throw IllegalStateException("Enable the active-session notification channel")
            val types = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or (if (hasLocation()) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0) else 0
            if (Build.VERSION.SDK_INT >= 29) startForeground(100, sharingNotification(), types) else startForeground(100, sharingNotification())
            projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, captureData)
            projection?.registerCallback(projectionCallback, main)
            session = UUID.randomUUID().toString(); currentSession = session; active = true
            Helper.log(this, "Screen sharing started; location and requests enabled")
            startCapture()
            listenForCommands()
            requestLocation()
            sendBroadcast(Intent(CHANGED).setPackage(packageName))
        } catch (e: Exception) {
            Helper.log(this, "Sharing failed: ${e.localizedMessage}"); disconnect()
        }
        return START_NOT_STICKY
    }
    private fun hasLocation() = getSystemService(android.location.LocationManager::class.java).isLocationEnabled && (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)
    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("helper-session", "Family Helper active session", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("helper-requests", "Family Helper requests", NotificationManager.IMPORTANCE_DEFAULT))
    }
    private fun notificationsVisible(): Boolean {
        val channel = getSystemService(NotificationManager::class.java).getNotificationChannel("helper-session")
        return NotificationManagerCompat.from(this).areNotificationsEnabled() && channel != null && channel.importance >= NotificationManager.IMPORTANCE_LOW
    }
    private fun sharingNotification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, HelperActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ShareService::class.java).setAction(STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, "helper-session").setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("Family Helper: sharing is active")
            .setContentText("Screen and location may be shared. Tap to view activity.").setContentIntent(open).setOngoing(true).setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "Disconnect Helper", stop).build()
    }
    private fun startCapture() {
        val metrics = resources.displayMetrics
        val width = 320
        val height = ((width.toFloat() * metrics.heightPixels / metrics.widthPixels).toInt().coerceIn(240, 1000))
        val thread = HandlerThread("helper-capture").also { it.start() }; worker = thread
        val handler = Handler(thread.looper)
        val imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2); reader = imageReader
        imageReader.setOnImageAvailableListener({ source ->
            val image = try { source.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            try {
                if (!active || System.currentTimeMillis() - lastFrame < 3000 || pendingFrame) return@setOnImageAvailableListener
                if (!notificationsVisible()) { main.post { disconnect() }; return@setOnImageAvailableListener }
                lastFrame = System.currentTimeMillis()
                val plane = image.planes[0]
                val paddedWidth = width + (plane.rowStride - plane.pixelStride * width) / plane.pixelStride
                val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(plane.buffer)
                val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
                val output = ByteArrayOutputStream(); cropped.compress(Bitmap.CompressFormat.JPEG, 45, output)
                if (cropped !== padded) cropped.recycle(); padded.recycle()
                val payload = JSONObject().put("image", Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP))
                val battery = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
                payload.put("battery", battery).put("capturedAt", System.currentTimeMillis())
                val loc = if (hasLocation()) location else null
                if (loc != null) payload.put("latitude", loc.latitude).put("longitude", loc.longitude).put("locationTime", loc.time)
                val (nonce, encrypted) = Helper.encrypt(key, payload.toString().toByteArray(Charsets.UTF_8), "$family|stream|$session")
                main.post { publish(nonce, encrypted) }
                if (System.currentTimeMillis() - lastLocationRequest > 20000) { lastLocationRequest = System.currentTimeMillis(); main.post { requestLocation() } }
            } catch (_: Exception) { /* A dropped frame must not stop the user's phone. */ }
            finally { image.close() }
        }, handler)
        display = projection?.createVirtualDisplay("Family Helper screen", width, height, metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, handler)
            ?: throw IllegalStateException("Unable to start screen capture")
    }
    private fun publish(nonce: String, encrypted: String) {
        if (!active || session != currentSession || pendingFrame) return
        pendingFrame = true
        db.document("families/$family/helper/current").set(mapOf("active" to true, "sessionId" to session, "nonce" to nonce, "ciphertext" to encrypted, "updatedAt" to FieldValue.serverTimestamp()))
            .addOnCompleteListener { pendingFrame = false }
    }
    private fun requestLocation() {
        if (!active || !hasLocation()) { location = null; return }
        try {
            LocationServices.getFusedLocationProviderClient(this).getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, CancellationTokenSource().token)
                .addOnSuccessListener { if (active) location = it }
        } catch (_: SecurityException) { location = null }
    }
    private fun listenForCommands() {
        commandListener = db.collection("families/$family/helperCommands").whereEqualTo("sessionId", session).addSnapshotListener { snapshots, _ ->
            if (!active || snapshots == null) return@addSnapshotListener
            for (change in snapshots.documentChanges) {
                if (change.type != DocumentChange.Type.ADDED || !seen.add(change.document.id)) continue
                try {
                    val doc = change.document
                    val plain = Helper.decrypt(key, doc.getString("nonce") ?: continue, doc.getString("ciphertext") ?: continue, "$family|command|$session|${doc.id}")
                    val request = JSONObject(String(plain, Charsets.UTF_8))
                    when (request.optString("type")) {
                        "ring" -> { Helper.log(this, "Family member requested a ring"); ring() }
                        "open_url", "open_app" -> {
                            val kind = request.optString("type")
                            val value = if (kind == "open_url") request.optString("url") else request.optString("package")
                            val uri = if (kind == "open_url") android.net.Uri.parse(value) else null
                            val valid = if (kind == "open_url") value.length <= 2048 && uri?.scheme in listOf("http", "https") && !uri?.host.isNullOrEmpty()
                                else value.length <= 255 && value.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+"))
                            if (valid) {
                                Helper.log(this, "Family member requested an app or link; approval required")
                                val tap = Intent(this, OpenLinkActivity::class.java).putExtra("kind", kind).putExtra("value", value).putExtra("session", session)
                                val pi = PendingIntent.getActivity(this, doc.id.hashCode(), tap, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                                requestNotifications.add(doc.id.hashCode())
                                NotificationManagerCompat.from(this).notify(doc.id.hashCode(), NotificationCompat.Builder(this, "helper-requests").setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("Family member requests an app or link").setContentText("Tap to review and approve or decline.").setContentIntent(pi).setAutoCancel(true).build())
                            }
                        }
                    }
                } catch (_: Exception) { Helper.log(this, "A request could not be authenticated") }
            }
        }
    }
    private fun stopRing() {
        ringStop?.let { main.removeCallbacks(it) }; ringStop = null
        val player = ringPlayer; ringPlayer = null
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        val audio = getSystemService(AudioManager::class.java)
        val old = ringPrevious; val max = ringMaximum; ringPrevious = null; ringMaximum = null
        try { if (old != null && max != null && audio.getStreamVolume(AudioManager.STREAM_ALARM) == max) audio.setStreamVolume(AudioManager.STREAM_ALARM, old, 0) } catch (_: Exception) {}
    }
    private fun ring() {
        stopRing()
        val audio = getSystemService(AudioManager::class.java)
        ringPrevious = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        ringMaximum = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        try {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, ringMaximum!!, 0)
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val p = MediaPlayer().also { ringPlayer = it }; p.setDataSource(this, uri); p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()); p.isLooping = true; p.prepare(); p.start()
            val stop = Runnable { stopRing() }; ringStop = stop; main.postDelayed(stop, 10000)
        } catch (_: Exception) { stopRing() }
    }
    private fun disconnect() {
        val wasActive = active && session == currentSession
        active = false; currentSession = ""; commandListener?.remove(); commandListener = null
        stopRing(); requestNotifications.forEach { NotificationManagerCompat.from(this).cancel(it) }; requestNotifications.clear()
        display?.release(); display = null; reader?.close(); reader = null; worker?.quitSafely(); worker = null
        val p = projection; projection = null
        try { p?.unregisterCallback(projectionCallback); p?.stop() } catch (_: Exception) {}
        if (wasActive) {
            try {
                val (nonce, encrypted) = Helper.encrypt(key, "{}".toByteArray(), "$family|stream|$session")
                db.document("families/$family/helper/current").set(mapOf("active" to false, "sessionId" to session, "nonce" to nonce, "ciphertext" to encrypted, "updatedAt" to FieldValue.serverTimestamp()))
                Helper.log(this, "Sharing disconnected")
            } catch (_: Exception) {}
        }
        sendBroadcast(Intent(CHANGED).setPackage(packageName))
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }
    override fun onDestroy() { if (active && session == currentSession) disconnect(); super.onDestroy() }
}
