package com.familyhelper.elder

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class HelperActivity : ComponentActivity() {
    private var error by mutableStateOf("")
    private var version by mutableIntStateOf(0)
    private val receiver = object : BroadcastReceiver() { override fun onReceive(context: Context?, intent: Intent?) { version++ } }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { version++ }
    private val capture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, ShareService::class.java).setAction(ShareService.START).putExtra("result", result.resultCode).putExtra("projection", result.data)
            ContextCompat.startForegroundService(this, intent)
            version++
        } else error = "Screen sharing was not approved."
    }
    override fun onResume() { super.onResume(); version++ }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(this, receiver, IntentFilter(ShareService.CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent { MaterialTheme { Page(version) } }
    }
    override fun onDestroy() { unregisterReceiver(receiver); super.onDestroy() }
    @Composable private fun Page(refresh: Int) {
        val p = Helper.prefs(this)
        var family by remember { mutableStateOf(p.getString("family", "") ?: "") }
        var code by remember { mutableStateOf("") }; var key by remember { mutableStateOf("") }
        var replacementKey by remember { mutableStateOf("") }
        var consent by remember { mutableStateOf(false) }; var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Family Helper", style = MaterialTheme.typography.headlineMedium)
            if (error.isNotEmpty()) { Text(error, color = MaterialTheme.colorScheme.error); TextButton(onClick = { error = "" }) { Text("Dismiss") } }
            if (family.isEmpty()) {
                Text("Consent: when you start a sharing session, your family member can view your screen and the location this phone provides, send a ring request, and ask you to open an app or web link. A persistent notification and the Android screen-sharing indicator are shown while sharing. You may disconnect at any time. Remote touch control, camera check-ins and unattended access are not enabled in this version.")
                Row { Checkbox(consent, { consent = it }); Text("I understand and agree to this setup.") }
                OutlinedTextField(code, { code = it.trim() }, label = { Text("One-time family ID:code") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(key, { key = it.trim() }, label = { Text("Separate private 64-character key") }, modifier = Modifier.fillMaxWidth())
                Text("Enter the private key given to you directly by your family member. Never send it to Firebase or paste it into the family-code field.")
                Button(enabled = consent && !busy, onClick = {
                    val parts = code.split(":")
                    if (parts.size != 2 || !parts.all { it.matches(Regex("[a-f0-9]{32}")) }) { error = "Invalid one-time family code."; return@Button }
                    try { Helper.decodeKey(key); p.edit().putString("key", key.lowercase()).apply() } catch (e: Exception) { error = e.message ?: "Invalid key"; return@Button }
                    busy = true
                    scope.launch {
                        try {
                            if (FirebaseAuth.getInstance().currentUser == null) FirebaseAuth.getInstance().signInAnonymously().await()
                            FirebaseFunctions.getInstance().getHttpsCallable("pairDevice").call(mapOf("familyId" to parts[0], "code" to parts[1])).await()
                            p.edit().putString("family", parts[0]).putBoolean("consent", true).apply(); family = parts[0]
                            Helper.log(this@HelperActivity, "Setup consent accepted")
                        } catch (e: Exception) { error = "Pairing failed: ${e.localizedMessage}" } finally { busy = false }
                    }
                }) { Text("Agree and pair") }
            } else {
                Text(if (ShareService.active) "● Sharing active — your screen may be visible to your family member." else "● Not sharing", color = if (ShareService.active) androidx.compose.ui.graphics.Color(0xff08772b) else MaterialTheme.colorScheme.onSurface)
                Text("Each session requires your approval in Android's screen-capture dialog. Stopping the session ends screen sharing, location and requests. Secure screens may appear blank.")
                Button(onClick = {
                    val requested = mutableListOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
                    if (Build.VERSION.SDK_INT >= 33) requested.add(Manifest.permission.POST_NOTIFICATIONS)
                    permissions.launch(requested.toTypedArray())
                }) { Text("Grant location and notification permissions") }
                Button(enabled = !ShareService.active, onClick = {
                    if (!NotificationManagerCompat.from(this@HelperActivity).areNotificationsEnabled() || (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@HelperActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)) { error = "Enable notifications before starting a session."; return@Button }
                    capture.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
                }) { Text("Start sharing — ask Android for approval") }
                Button(onClick = {
                    startService(Intent(this@HelperActivity, ShareService::class.java).setAction(ShareService.STOP)); version++
                }) { Text("Disconnect Helper") }
                OutlinedTextField(replacementKey, { replacementKey = it.trim() }, enabled = !ShareService.active, label = { Text("New 64-character private key (optional)") }, modifier = Modifier.fillMaxWidth())
                TextButton(enabled = !ShareService.active, onClick = {
                    try { Helper.decodeKey(replacementKey); p.edit().putString("key", replacementKey.lowercase()).apply(); replacementKey = ""; Helper.log(this@HelperActivity, "Private session key changed"); version++ }
                    catch (e: Exception) { error = e.message ?: "Invalid key" }
                }) { Text("Update key while disconnected") }
                Text("Activity log (visible on this phone)", style = MaterialTheme.typography.titleMedium)
                Text(p.getString("log", "No activity yet.") ?: "No activity yet.")
                TextButton(onClick = { version++ }) { Text("Refresh status and log") }
            }
        }
    }
}
