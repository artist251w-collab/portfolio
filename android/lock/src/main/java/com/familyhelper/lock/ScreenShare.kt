package com.familyhelper.lock

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Consent-first screen viewing. The phone user must (1) opt in once on this phone, and (2) approve
 * Android's own screen-capture dialog for every single session. There is exactly one visible session
 * at a time, a persistent notification with a Stop action, and no remote touch or key control.
 *
 * Frames are low-resolution JPEGs encrypted with the existing per-family key and stored only in
 * `screenFrame/current`, which is overwritten. Frames stop when the session doc says the session is
 * inactive, when the user stops, on the 30-minute cap, or when Android withdraws the projection.
 */
object ScreenShare {
    const val CHANGED = "com.familyhelper.lock.SCREEN_CHANGED"
    const val CHANNEL = "screen-share-session"
    const val START = "com.familyhelper.lock.SCREEN_START"
    const val STOP = "com.familyhelper.lock.SCREEN_STOP"
    const val MAX_SESSION_MS = 30 * 60 * 1000L
    const val STARTING_NOTIFICATION_ID = 100
    const val ACTIVE_NOTIFICATION_ID = 101
    const val ENDED_NOTIFICATION_ID = 102
    const val FRAME_INTERVAL_MS = 1200L
    @Volatile var active = false
    @Volatile var sessionId = ""

    fun prefs(c: Context) = LockPolicy.prefs(c)
    fun consent(c: Context) = prefs(c).getBoolean("screenConsent", false)
    fun epoch(c: Context) = prefs(c).getString("screenEpoch", "") ?: ""
    /** Screen viewing also needs the paired, provisioned, Device Owner state that Phases 1-3 require. */
    fun enabled(c: Context) = consent(c) && epoch(c).isNotEmpty() && prefs(c).getBoolean("ready", false) && LockPolicy.owner(c)
    fun managerName(c: Context) = prefs(c).getString("manager", "Your family member") ?: "Your family member"
    fun channel(c: Context): NotificationChannel {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Visible screen sharing", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown for the whole time your screen can be viewed"
            setShowBadge(true)
        })
        return nm.getNotificationChannel(CHANNEL)!!
    }
    fun notificationsReady(c: Context) = NotificationManagerCompat.from(c).areNotificationsEnabled() &&
        channel(c).importance >= NotificationManager.IMPORTANCE_LOW
    fun sessionDoc(c: Context) = FirebaseFirestore.getInstance().document("families/${LockPolicy.family(c)}/screenSession/current")
    private fun frameDoc(c: Context) = FirebaseFirestore.getInstance().document("families/${LockPolicy.family(c)}/screenFrame/current")
    suspend fun publishConsent(c: Context) {
        val family = LockPolicy.family(c)
        if (family.isBlank() || !prefs(c).getBoolean("ready", false)) return
        FirebaseFirestore.getInstance().document("families/$family/screenConsent/current")
            .set(mapOf("enabled" to consent(c), "epoch" to epoch(c), "updatedAt" to FieldValue.serverTimestamp())).await()
    }
    fun setConsent(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("screenConsent", on).putString("screenEpoch", UUID.randomUUID().toString()).apply()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { try { publishConsent(c) } catch (_: Exception) { } }
        event(c, if (on) "consent_on" else "consent_off", if (on) "Screen sharing allowed; each session still needs Android's approval." else "Screen sharing permission withdrawn on the phone.")
        broadcast(c)
    }
    fun event(c: Context, type: String, message: String) {
        val family = LockPolicy.family(c)
        if (family.isBlank() || !prefs(c).getBoolean("ready", false)) return
        FirebaseFirestore.getInstance().collection("families/$family/screenEvents").add(mapOf("type" to type, "message" to message.take(300), "createdAt" to FieldValue.serverTimestamp()))
        broadcast(c)
    }
    fun recordDenied(c: Context) = event(c, "denied", "Screen capture was not approved; no sharing started.")
    fun broadcast(c: Context) = c.sendBroadcast(Intent(CHANGED).setPackage(c.packageName))
    fun requestStop(c: Context) {
        try { ContextCompat.startForegroundService(c, Intent(c, ScreenShareService::class.java).setAction(STOP)) } catch (_: Exception) { }
    }
    fun clearFrame(c: Context) {
        val family = LockPolicy.family(c)
        if (family.isBlank()) return
        try { frameDoc(c).delete() } catch (_: Exception) { }
    }
    /** Called when the owner or the server ends the session; the phone stops even without a local tap. */
    suspend fun endSessionOnServer(c: Context, family: String) {
        try {
            FirebaseFunctions.getInstance().getHttpsCallable("endScreenSession").call(mapOf("familyId" to family)).await()
        } catch (_: Exception) {
            // Local capture still stops; only the server record may lag.
        }
    }
}

class ScreenShareService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var beginJob: Job? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var sessionListener: ListenerRegistration? = null
    private var family = ""
    private var session = ""
    private var key = byteArrayOf()
    private var lastFrame = 0L
    @Volatile private var publishing = false
    @Volatile private var stopping = false
    private val cap = Runnable { stopSharing("The 30-minute session limit ended screen sharing.") }
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() { stopSharing("Android or the phone user stopped screen capture.", callServer = true) }
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ScreenShare.STOP) { stopSharing("You stopped screen sharing."); return START_NOT_STICKY }
        if (intent?.action != ScreenShare.START || ScreenShare.active) {
            if (!ScreenShare.active) stopSelf()
            return START_NOT_STICKY
        }
        try {
            family = LockPolicy.family(this)
            key = LockPolicy.prefs(this).getString("key", "").orEmpty().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            require(family.isNotBlank() && key.size == 32) { "This phone is not paired" }
            require(ScreenShare.enabled(this)) { "Screen sharing is not enabled on this phone" }
            require(ScreenShare.notificationsReady(this)) { "Visible notifications are disabled" }
            @Suppress("DEPRECATION") val data = intent.getParcelableExtra<Intent>("projection") ?: error("Missing capture approval")
            val code = intent.getIntExtra("result", Activity.RESULT_CANCELED)
            require(code == Activity.RESULT_OK && data != null) { "Screen capture was not approved" }
            // Channel constant is the notification ID; the channel id comes from the notification builder.
            startForeground(ScreenShare.STARTING_NOTIFICATION_ID, startingNotification())
            projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data) ?: error("Capture was refused")
            projection?.registerCallback(projectionCallback, main)
            session = UUID.randomUUID().toString()
            ScreenShare.sessionId = session
            beginJob = scope.launch {
                try {
                    FirebaseFunctions.getInstance().getHttpsCallable("beginScreenSession")
                        .call(mapOf("familyId" to family, "sessionId" to session, "epoch" to ScreenShare.epoch(this@ScreenShareService))).await()
                    ScreenShare.active = true
                    startCapture()
                    watchSession()
                    main.postDelayed(cap, ScreenShare.MAX_SESSION_MS)
                    showNotification()
                    ScreenShare.event(this@ScreenShareService, "started", "Session started after Android's screen-capture approval.")
                    ScreenShare.broadcast(this@ScreenShareService)
                } catch (e: Exception) {
                    stopSharing("The server did not accept the session: ${e.localizedMessage ?: "unknown error"}")
                }
            }
        } catch (e: Exception) {
            ScreenShare.event(this, "error", "Screen sharing could not start: ${e.localizedMessage ?: "unknown error"}")
            tearDown()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startingNotification(): Notification = NotificationCompat.Builder(this, ScreenShare.CHANNEL)
        .setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("Screen sharing with ${ScreenShare.managerName(this)}")
        .setContentText("Connecting…").setOngoing(true).setCategory(NotificationCompat.CATEGORY_SERVICE).build()

    private fun stopIntent() = PendingIntent.getService(this, 2, Intent(this, ScreenShareService::class.java).setAction(ScreenShare.STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun showNotification() {
        val open = PendingIntent.getActivity(this, 3, Intent(this, LockActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, ScreenShare.CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Screen sharing with ${ScreenShare.managerName(this)}")
            .setContentText("Your screen is visible to your family member. Tap Stop to end it now.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Your screen is visible to your family member. This stays on until you tap Stop. Android also shows its own screen-capture indicator."))
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "Stop sharing", stopIntent()).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ScreenShare.ACTIVE_NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(ScreenShare.ACTIVE_NOTIFICATION_ID, n)
    }

    private fun startCapture() {
        val metrics = resources.displayMetrics
        val width = 360
        val height = ((width.toFloat() * metrics.heightPixels / metrics.widthPixels).toInt()).coerceIn(240, 1000)
        val thread = HandlerThread("screen-share-capture").also { it.start() }; worker = thread
        val handler = Handler(thread.looper)
        val imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2); reader = imageReader
        imageReader.setOnImageAvailableListener({ source ->
            val image = try { source.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (!ScreenShare.active || session != ScreenShare.sessionId || now - lastFrame < ScreenShare.FRAME_INTERVAL_MS || publishing) return@setOnImageAvailableListener
                lastFrame = now
                val plane = image.planes[0]
                val paddedWidth = width + (plane.rowStride - plane.pixelStride * width) / plane.pixelStride
                val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(plane.buffer)
                val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
                val output = ByteArrayOutputStream(); cropped.compress(Bitmap.CompressFormat.JPEG, 40, output)
                if (cropped !== padded) cropped.recycle(); padded.recycle()
                publishFrame(output.toByteArray())
            } catch (_: Throwable) {
                // A single dropped frame must not end the session.
            } finally { try { image.close() } catch (_: Throwable) { } }
        }, handler)
        val created = projection?.createVirtualDisplay("Family Helper screen sharing", width, height, metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, handler)
        if (created == null) { safetyStop(); error("Unable to start screen capture") }
        display = created
    }

    private fun publishFrame(jpeg: ByteArray) {
        if (publishing) return
        publishing = true
        val current = session
        val nonce: String
        val ciphertext: String
        try {
            val payload = JSONObject().put("image", Base64.encodeToString(jpeg, Base64.NO_WRAP)).put("capturedAt", System.currentTimeMillis())
            val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv))
            cipher.updateAAD("$family|screen|$current".toByteArray())
            nonce = Base64.encodeToString(iv, Base64.NO_WRAP)
            ciphertext = Base64.encodeToString(cipher.doFinal(payload.toString().toByteArray()), Base64.NO_WRAP)
        } catch (_: Exception) {
            publishing = false; return
        }
        scope.launch {
            try {
                val ok = ScreenShareSender.publish(this@ScreenShareService, family, current, nonce, ciphertext)
                if (!ok && ScreenShare.active && current == session) lastFrame = 0L
            } finally { publishing = false }
        }
    }

    /** The server owns the session record, so an owner-initiated end arrives as a document change. */
    private fun safetyStop() { main.post(safety) }
    private fun watchSession() {
        sessionListener = FirebaseFirestore.getInstance().document("families/$family/screenSession/current")
            .addSnapshotListener { snap, _ ->
                if (!ScreenShare.active || session.isEmpty()) return@addSnapshotListener
                val live = snap?.getBoolean("active") == true && snap.getString("sessionId") == session
                if (!live) stopSharing(if (snap?.getString("stoppedBy") == "owner") "Your family member ended the session." else "The session was ended.", callServer = false)
            }
    }

    private fun fadeNotification(message: String) {
        val n = NotificationCompat.Builder(this, ScreenShare.CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Screen sharing ended").setContentText(message).setOngoing(false)
            .setAutoCancel(true).setContentIntent(PendingIntent.getActivity(this, 3, Intent(this, LockActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build()
        try { NotificationManagerCompat.from(this).notify(ScreenShare.ENDED_NOTIFICATION_ID, n) } catch (_: SecurityException) { }
    }

    private fun stopSharing(reason: String, callServer: Boolean = true) {
        if (stopping) return
        stopping = true
        val wasActive = ScreenShare.active || session.isNotEmpty()
        ScreenShare.active = false; ScreenShare.sessionId = ""
        ScreenShare.clearFrame(this)
        try { ScreenShare.event(this, "stopped", reason) } catch (_: Exception) { }
        if (callServer && family.isNotBlank()) {
            val f = family
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { ScreenShare.endSessionOnServer(this@ScreenShareService, f) }
        }
        tearDown()
        fadeNotification(reason)
        ScreenShare.broadcast(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        if (!wasActive) stopping = false
    }

    private val safety = Runnable {
        // If anything below throws, the user's phone must not be left capturing.
        try { ScreenShare.active = false; tearDown() } catch (_: Throwable) { }
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) { }
        stopSelf()
    }
    private fun tearDown() {
        beginJob?.cancel(); beginJob = null
        sessionListener?.remove(); sessionListener = null
        main.removeCallbacks(cap)
        display?.release(); display = null
        reader?.close(); reader = null
        worker?.quitSafely(); worker = null
        val p = projection; projection = null
        try { p?.unregisterCallback(projectionCallback); p?.stop() } catch (_: Exception) { }
    }

    override fun onDestroy() {
        ScreenShare.active = false
        tearDown()
        super.onDestroy()
    }
}
