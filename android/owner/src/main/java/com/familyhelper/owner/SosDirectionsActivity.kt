package com.familyhelper.owner

import android.content.Intent
import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import java.text.DateFormat
import java.util.Date

class SosDirectionsActivity : ComponentActivity() {
    private var status by mutableStateOf("Loading the SOS alert…")
    private var latitude by mutableStateOf<Double?>(null)
    private var longitude by mutableStateOf<Double?>(null)
    private var fixTime by mutableLongStateOf(0)
    private var fresh by mutableStateOf(false)
    private var listener: ListenerRegistration? = null
    private var fixListener: ListenerRegistration? = null
    private var authListener: FirebaseAuth.AuthStateListener? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val family = intent.getStringExtra("familyId") ?: ""; val alert = intent.getStringExtra("alertId") ?: ""
        setContent { MaterialTheme { Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("SOS: help needed", style = MaterialTheme.typography.headlineMedium)
            Text(status)
            if (latitude != null && longitude != null) {
                Text("Location fix: ${if (fixTime > 0) DateFormat.getDateTimeInstance().format(Date(fixTime)) else "time unknown"}")
                Text("$latitude, $longitude")
                Text("Opening navigation shares these coordinates with the navigation app. If navigation is unavailable, a map pin will be offered instead.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = {
                    val lat = latitude; val lon = longitude
                    if (lat != null && lon != null) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$lat,$lon")))
                        } catch (_: ActivityNotFoundException) {
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon")))
                                status = "Navigation is unavailable; a map pin was opened instead."
                            } catch (_: ActivityNotFoundException) { status = "No navigation or maps app is available." } catch (_: SecurityException) { status = "Android blocked opening the maps app." }
                        } catch (_: SecurityException) { status = "Android blocked opening the navigation app." }
                    }
                }) { Text("Open directions") }
            }
            if (FirebaseAuth.getInstance().currentUser == null) Button(onClick = { startActivity(Intent(this@SosDirectionsActivity, OwnerActivity::class.java)) }) { Text("Sign in to Family Helper Owner") }
        } } }
        if (!family.matches(Regex("[a-f0-9]{32}")) || !alert.matches(Regex("[a-zA-Z0-9]{20}"))) { status = "Invalid alert."; return }
        val auth = FirebaseAuth.getInstance()
        val initialUid = auth.currentUser?.uid
        if (initialUid == null) { status = "Sign in to view this alert. Then open it from the family screen."; return }
        authListener = FirebaseAuth.AuthStateListener { state ->
            if (state.currentUser?.uid != initialUid) {
                listener?.remove(); listener = null; fixListener?.remove(); fixListener = null
                latitude = null; longitude = null; fixTime = 0; fresh = false
                status = "Your account changed. Sign in and reopen this alert from the family screen."
            }
        }.also { auth.addAuthStateListener(it) }
        val db = FirebaseFirestore.getInstance()
        listener = db.document("families/$family/sosAlerts/$alert").addSnapshotListener { snap, error ->
            if (error != null) { status = "Could not read the alert: ${error.localizedMessage}"; return@addSnapshotListener }
            if (snap?.exists() != true) { status = "Alert unavailable."; return@addSnapshotListener }
            if (!fresh) try {
                val obj = LocationOwnerCrypto.open(this, family, "sos", alert, snap.getString("nonce") ?: "", snap.getString("ciphertext") ?: "")
                if (obj.has("latitude") && obj.has("longitude")) setFix(obj.getDouble("latitude"), obj.getDouble("longitude"), obj.optLong("fixTime"), false)
                else status = "SOS received. No location fix was available yet; waiting for an update."
            } catch (_: Exception) { status = "Unable to decrypt this SOS. Verify your owner account and family key." }
        }
        fixListener = db.document("families/$family/sosFixes/$alert").addSnapshotListener { snap, _ ->
            if (snap?.exists() == true) try {
                val obj = LocationOwnerCrypto.open(this, family, "sos-fix", alert, snap.getString("nonce") ?: "", snap.getString("ciphertext") ?: "")
                if (obj.has("latitude") && obj.has("longitude")) setFix(obj.getDouble("latitude"), obj.getDouble("longitude"), obj.optLong("fixTime"), true)
            } catch (_: Exception) { }
        }
    }
    private fun setFix(lat: Double, lon: Double, time: Long, isFresh: Boolean) {
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return
        latitude = lat; longitude = lon; fixTime = time; fresh = isFresh; status = if (isFresh) "SOS received. A later location fix is available." else "SOS received. This is the most recent cached fix supplied with the alert."
    }
    override fun onDestroy() {
        listener?.remove(); fixListener?.remove()
        authListener?.let { FirebaseAuth.getInstance().removeAuthStateListener(it) }
        super.onDestroy()
    }
}
