package com.familyhelper.lock

import android.content.Context
import android.location.Location
import android.os.VibrationEffect
import android.os.VibratorManager
import android.widget.Toast
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

object Sos {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile private var sending = false
    fun send(context: Context, result: (String) -> Unit) {
        if (sending) { result("An SOS is already being sent."); return }
        sending = true
        val c = context.applicationContext; val family = LockPolicy.family(c)
        if (family.isBlank()) { sending = false; result("This phone is not paired. SOS was not sent."); return }
        val db = FirebaseFirestore.getInstance(); val alert = db.collection("families/$family/sosAlerts").document()
        // A separate, optional fresh fix may arrive after the immediate encrypted SOS.
        if (LocationData.permission(c)) scope.launch {
            val token = CancellationTokenSource()
            try {
                val fix = withTimeoutOrNull(15000) { LocationServices.getFusedLocationProviderClient(c).getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, token.token).await() }
                if (fix != null) {
                    LocationData.addLocal(c, fix, "SOS")
                    val (nonce, ciphertext) = LocationData.seal(c, "sos-fix", alert.id, LocationData.payload(c, fix, "sos"))
                    db.document("families/$family/sosFixes/${alert.id}").set(mapOf("nonce" to nonce, "ciphertext" to ciphertext, "createdAt" to FieldValue.serverTimestamp())).await()
                }
            } catch (_: Exception) { } finally { token.cancel() }
        }
        scope.launch {
            try {
                val last: Location? = try { if (LocationData.permission(c)) withTimeoutOrNull(1200) { LocationServices.getFusedLocationProviderClient(c).lastLocation.await() } else null } catch (_: Exception) { null }
                val recent = last?.takeIf { it.time > 0 && System.currentTimeMillis() - it.time in 0L..300_000L }
                if (recent != null) LocationData.addLocal(c, recent, "SOS")
                val (nonce, ciphertext) = LocationData.seal(c, "sos", alert.id, LocationData.payload(c, recent, "sos"))
                val task = alert.set(mapOf("kind" to "sos", "nonce" to nonce, "ciphertext" to ciphertext, "createdAt" to FieldValue.serverTimestamp()))
                val ack = withTimeoutOrNull(10000) { task.await(); true } ?: false
                if (ack) {
                    try { c.getSystemService(VibratorManager::class.java).defaultVibrator.vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE)) } catch (_: Exception) { }
                    result(if (recent != null) "SOS reached the server with a recent fix. Owner notification is not guaranteed." else "SOS reached the server without a fix yet. Owner notification is not guaranteed.")
                } else result("SOS is not confirmed. It may be sent later; use another way to get help.")
            } catch (_: Exception) { result("SOS could not be confirmed. Use another way to get help.") }
            finally { sending = false }
        }
    }
}
