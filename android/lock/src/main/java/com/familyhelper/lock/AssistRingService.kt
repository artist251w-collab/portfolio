package com.familyhelper.lock

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AssistRingService : Service() {
    companion object {
        const val START = "com.familyhelper.lock.RING_START"
        const val STOP = "com.familyhelper.lock.RING_STOP"
        @Volatile var ringing = false
        fun recoverVolume(c: android.content.Context) {
            if (ringing) return
            val prefs = LockPolicy.prefs(c)
            if (!prefs.getBoolean("assistVolumeDirty", false)) return
            try {
                val audio = c.getSystemService(AudioManager::class.java)
                val old = prefs.getInt("assistPreviousVolume", -1)
                val max = prefs.getInt("assistMaximumVolume", -1)
                if (old >= 0 && max >= 0 && audio.getStreamVolume(AudioManager.STREAM_ALARM) == max) audio.setStreamVolume(AudioManager.STREAM_ALARM, old, 0)
                prefs.edit().remove("assistVolumeDirty").remove("assistPreviousVolume").remove("assistMaximumVolume").apply()
            } catch (_: Exception) { }
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var previous: Int? = null
    private var maximum: Int? = null
    private var commandId: String? = null
    private var ended = false
    private val visibilityMonitor = object : Runnable {
        override fun run() {
            if (!ringing) return
            if (!Assist.enabled(this@AssistRingService) || !Assist.notificationsReady(this@AssistRingService)) stopSelf()
            else handler.postDelayed(this, 1000)
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { commandId?.let { Assist.finishAsync(this, it, "declined", "The phone user stopped the ring request.") }; stopSelf(); return START_NOT_STICKY }
        val id = intent?.getStringExtra("commandId")
        if (intent?.action != START || id == null) { stopSelf(); return START_NOT_STICKY }
        if (commandId != null) { Assist.finishAsync(this, id, "failed", "The phone was already processing a ring."); return START_NOT_STICKY }
        commandId = id
        try {
            Assist.notificationsReady(this)
            startForeground(2201, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (_: Exception) {
            Assist.finishAsync(this, id, "failed", "Android did not allow a visible foreground alarm."); stopSelf(); return START_NOT_STICKY
        }
        scope.launch {
            try {
                val doc = Assist.begin(this@AssistRingService, id) ?: run { stopSelf(); return@launch }
                if (doc.getString("kind") != "ring" || !Assist.authorizedFor(this@AssistRingService, doc) || !Assist.notificationsReady(this@AssistRingService)) {
                    Assist.finish(this@AssistRingService, id, "declined", "Remote assistance was disabled."); stopSelf(); return@launch
                }
                val audio = getSystemService(AudioManager::class.java)
                previous = audio.getStreamVolume(AudioManager.STREAM_ALARM); maximum = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                LockPolicy.prefs(this@AssistRingService).edit().putBoolean("assistVolumeDirty", true).putInt("assistPreviousVolume", previous!!).putInt("assistMaximumVolume", maximum!!).commit()
                audio.setStreamVolume(AudioManager.STREAM_ALARM, maximum!!, 0)
                val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                val p = MediaPlayer().also { player = it }
                p.setDataSource(this@AssistRingService, sound)
                p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                p.isLooping = true; p.prepare(); p.start(); ringing = true
                handler.postDelayed({ stopSelf() }, 30_000) // Timeout must not depend on a network acknowledgement.
                handler.post(visibilityMonitor)
                Assist.publishStatusAsync(this@AssistRingService)
                val banner = Intent(this@AssistRingService, AssistNoticeActivity::class.java).putExtra("ringBanner", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                try { ContextCompat.startActivity(this@AssistRingService, banner, null) } catch (_: Exception) { }
                Assist.finish(this@AssistRingService, id, "completed", "Alarm started for up to 30 seconds; silent mode and Do Not Disturb may suppress sound.")
            } catch (e: Exception) {
                Assist.finishAsync(this@AssistRingService, id, "failed", "Could not start alarm: ${e.localizedMessage ?: "unknown error"}"); stopSelf()
            }
        }
        return START_NOT_STICKY
    }
    private fun notification(): Notification {
        val who = LockPolicy.prefs(this).getString("manager", "Your family member") ?: "Your family member"
        val stop = PendingIntent.getService(this, 2201, Intent(this, AssistRingService::class.java).setAction(STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val view = PendingIntent.getActivity(this, 2202, Intent(this, AssistNoticeActivity::class.java).putExtra("ringBanner", true), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, Assist.CHANNEL).setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("Ringing requested by $who").setContentText("Tap to see the banner or stop the alarm.")
            .setOngoing(true).setContentIntent(view).addAction(0, "Stop", stop).build()
    }
    override fun onDestroy() {
        if (!ended) {
            ended = true; handler.removeCallbacksAndMessages(null)
            try { player?.stop() } catch (_: Exception) { }
            try { player?.release() } catch (_: Exception) { }
            player = null
            val audio = getSystemService(AudioManager::class.java); val old = previous; val max = maximum
            try { if (old != null && max != null && audio.getStreamVolume(AudioManager.STREAM_ALARM) == max) audio.setStreamVolume(AudioManager.STREAM_ALARM, old, 0) } catch (_: Exception) { }
            ringing = false; recoverVolume(this); Assist.publishStatusAsync(this)
        }
        scope.cancel(); super.onDestroy()
    }
}
