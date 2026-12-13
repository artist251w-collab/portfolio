package com.familyhelper.owner

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class OwnerMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) { OwnerTokenWorker.enqueue(this) }
    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["kind"] == "family-sos") {
            val family = message.data["familyId"] ?: return
            val alert = message.data["alertId"] ?: return
            if (!family.matches(Regex("[a-f0-9]{32}")) || !alert.matches(Regex("[a-zA-Z0-9]{20}"))) return
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("owner-sos", "SOS alerts", NotificationManager.IMPORTANCE_HIGH))
            val open = Intent(this, SosDirectionsActivity::class.java).putExtra("familyId", family).putExtra("alertId", alert)
            val pi = PendingIntent.getActivity(this, alert.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n = NotificationCompat.Builder(this, "owner-sos").setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle("SOS: help needed")
                .setContentText("Tap to view the alert and directions.").setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_ALARM).setContentIntent(pi).setAutoCancel(true).build()
            try { NotificationManagerCompat.from(this).notify(alert.hashCode(), n) } catch (_: SecurityException) { }
            return
        }
        val title = message.notification?.title ?: return
        val body = message.notification?.body ?: "Open Family Helper Owner."
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("owner-alerts", "Family Helper alerts", NotificationManager.IMPORTANCE_HIGH))
        val intent = PendingIntent.getActivity(this, 0, Intent(this, OwnerActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try { NotificationManagerCompat.from(this).notify(message.messageId?.hashCode() ?: 1, NotificationCompat.Builder(this, "owner-alerts").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(body).setContentIntent(intent).setAutoCancel(true).build()) } catch (_: SecurityException) {}
    }
}
