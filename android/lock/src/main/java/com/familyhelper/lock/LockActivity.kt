package com.familyhelper.lock

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class LockActivity : ComponentActivity() {
    private var version by mutableIntStateOf(0)
    private val locationPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { version++ }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { version++ }
    }
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { Assist.publishStatusAsync(this@LockActivity) }
    }
    private var policyListener: com.google.firebase.firestore.ListenerRegistration? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(this, receiver, IntentFilter(LockPolicy.REFRESH), ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply { addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_SCREEN_OFF) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("app-lock-heartbeat", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<PolicyWorker>(15, TimeUnit.MINUTES).build())
        setContent { MaterialTheme { Home(version) } }
    }
    override fun onResume() {
        super.onResume(); version++; AssistRingService.recoverVolume(this)
        if (!LockPolicy.prefs(this).getBoolean("ready", false)) { startActivity(Intent(this, OnboardingActivity::class.java)); return }
        if (!LockPolicy.owner(this)) return
        try {
            LockPolicy.applyManagedPolicy(this)
            if (!LockPolicy.prefs(this).getBoolean("maintenance", false)) startLockTask()
            showProtectionNotification()
        } catch (_: Exception) { }
        lifecycleScope.launch { try { LockPolicy.reportStatus(this@LockActivity); Assist.publishStatus(this@LockActivity); Assist.enqueuePending(this@LockActivity) } catch (_: Exception) {} }
        val id = LockPolicy.family(this)
        if (policyListener == null && id.isNotBlank()) policyListener = FirebaseFirestore.getInstance().document("families/$id/appLock/policy").addSnapshotListener { _, e -> if (e == null) PolicyWorker.enqueue(this) }
    }
    override fun onDestroy() { policyListener?.remove(); unregisterReceiver(receiver); unregisterReceiver(screenReceiver); super.onDestroy() }
    private fun showProtectionNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("protection", "Family Helper protection", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, LockActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val manager = LockPolicy.prefs(this).getString("manager", "Family member")
        val notification = NotificationCompat.Builder(this, "protection").setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle("Protected by Family Helper")
            .setContentText("Managed by $manager · tap to request a change").setContentIntent(open).setOngoing(true).build()
        try { NotificationManagerCompat.from(this).notify(10, notification) } catch (_: SecurityException) { }
    }
    @Composable private fun Home(refresh: Int) {
        val p = LockPolicy.prefs(this); val ready = p.getBoolean("ready", false); val maintenance = p.getBoolean("maintenance", false)
        var pin by remember { mutableStateOf("") }; var enterPin by remember { mutableStateOf(false) }; var working by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf("") }; var now by remember { mutableLongStateOf(System.currentTimeMillis()) }; var requestId by remember { mutableStateOf(p.getString("requestId", "") ?: "") }; var requestStatus by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
        DisposableEffect(requestId) {
            val reg = if (requestId.isNotEmpty()) FirebaseFirestore.getInstance().document("families/${LockPolicy.family(this@LockActivity)}/lockRequests/$requestId").addSnapshotListener { snap, _ -> requestStatus = snap?.getString("decision") ?: "" } else null
            onDispose { reg?.remove() }
        }
        val cooldown = p.getLong("cooldownUntil", 0L); val remaining = ((cooldown - now + 999) / 1000).coerceAtLeast(0)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Family Helper", style = MaterialTheme.typography.headlineMedium)
            if (!ready || !LockPolicy.owner(this@LockActivity)) {
                Text("Protection is not active. This phone must be provisioned as a Device Owner and setup completed.")
                Button(onClick = { startActivity(Intent(this@LockActivity, OnboardingActivity::class.java)) }) { Text("Complete setup") }
            } else {
                val actualLock = getSystemService(ActivityManager::class.java).lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
                Text(if (maintenance) "Protection off — Owner maintenance" else if (actualLock) "Protected by Family Helper" else "Protection could not start; contact the owner.", style = MaterialTheme.typography.titleMedium)
                Text("Managed by ${p.getString("manager", "Family member")}. This protection is visible and can be changed with the Owner PIN.")
                Text("Location, lost-phone requests and remote assistance each have their own controls below. You can turn them off separately. Screen sharing is optional and needs Android's approval for every session; remote touch control and identification photos are not included.", style = MaterialTheme.typography.bodySmall)
                if (!NotificationManagerCompat.from(this@LockActivity).areNotificationsEnabled()) Text("Protection notifications are disabled in Android settings.", color = MaterialTheme.colorScheme.error)
                Button(onClick = {
                    val id = LockPolicy.family(this@LockActivity)
                    FirebaseFirestore.getInstance().collection("families/$id/lockRequests").add(mapOf("decision" to "pending", "createdAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()))
                        .addOnSuccessListener { requestId = it.id; p.edit().putString("requestId", it.id).apply(); message = "Request sent." }
                        .addOnFailureListener { message = "Could not send request; try again when online." }
                }) { Text("Request change") }
                if (requestStatus.isNotEmpty()) Text("Latest request: $requestStatus")
                if (message.isNotEmpty()) Text(message)
                LocationSection(
                    onRequestLocation = { locationPermissions.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) },
                    onBackgroundSettings = { try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (_: Exception) { } }
                )
                if (ScreenShare.active) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Screen sharing with ${ScreenShare.managerName(this@LockActivity)}", style = MaterialTheme.typography.titleMedium)
                            Text("Your screen is visible now. Android also shows its capture indicator.")
                            Button(onClick = { ScreenShare.requestStop(this@LockActivity); version++ }) { Text("Stop sharing") }
                        }
                    }
                }
                LostPhoneSection()
                ScreenShareSection()
                AssistSection()
                if (maintenance) {
                    Text("Owner maintenance is active. Settings and installation are available until protection is re-enabled.")
                    Button(onClick = { try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) { message = "Settings unavailable" } }) { Text("Settings") }
                    Button(onClick = { try { val store = packageManager.getLaunchIntentForPackage("com.android.vending") ?: error("Store not installed"); startActivity(store) } catch (_: Exception) { message = "Play Store unavailable" } }) { Text("Play Store") }
                    LockPolicy.deviceLaunchers(this@LockActivity).forEach { (name, intent) -> Button(onClick = { try { startActivity(intent) } catch (_: Exception) { message = "Launcher unavailable" } }) { Text("Open app drawer ($name)") } }
                    Button(onClick = {
                        try { LockPolicy.maintenance(this@LockActivity, false); LockPolicy.applyManagedPolicy(this@LockActivity); startLockTask(); showProtectionNotification(); version++; lifecycleScope.launch { try { LockPolicy.reportStatus(this@LockActivity) } catch (_: Exception) {} } }
                        catch (e: Exception) { message = "Could not re-enable protection: ${e.localizedMessage}" }
                    }) { Text("Re-enable protection") }
                } else {
                    LockPolicy.intents(this@LockActivity).forEach { (name, intent) -> Button(onClick = { try { startActivity(intent) } catch (_: Exception) { message = "$name is unavailable." } }, modifier = Modifier.fillMaxWidth().height(58.dp)) { Text(name) } }
                    TextButton(onClick = { enterPin = !enterPin }) { Text("Owner options") }
                    if (enterPin) {
                        Text("Enter the Owner PIN to open Settings, the app drawer and installation controls.")
                        if (remaining > 0) Text("Too many attempts. Try again in $remaining seconds.")
                        OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(6) }, label = { Text("6-digit Owner PIN") }, visualTransformation = PasswordVisualTransformation())
                        Button(enabled = remaining == 0L && !working, onClick = {
                            if (pin.length != 6) { message = "Enter all 6 digits."; return@Button }
                            working = true; val entered = pin; pin = ""
                            scope.launch {
                                val valid = withContext(Dispatchers.Default) { LockPolicy.validPin(this@LockActivity, entered) }
                                if (valid) {
                                    try {
                                        p.edit().putInt("attempts", 0).putLong("cooldownUntil", 0).apply()
                                        stopLockTask(); LockPolicy.maintenance(this@LockActivity, true); message = "Owner maintenance enabled."; enterPin = false; version++
                                        lifecycleScope.launch { try { LockPolicy.reportStatus(this@LockActivity) } catch (_: Exception) {} }
                                    } catch (e: Exception) { message = "Could not enter maintenance: ${e.localizedMessage}" }
                                } else {
                                    val failures = p.getInt("attempts", 0) + 1
                                    if (failures >= 3) {
                                        p.edit().putInt("attempts", 0).putLong("cooldownUntil", System.currentTimeMillis() + 60_000).apply()
                                        LockPolicy.event(this@LockActivity, "pin_cooldown", "Three incorrect Owner PIN attempts; a cooldown started.")
                                        message = "Incorrect PIN. Cooldown started."
                                    } else { p.edit().putInt("attempts", failures).apply(); message = "Incorrect PIN." }
                                }
                                working = false
                            }
                        }) { Text("Unlock owner options") }
                    }
                }
            }
        }
    }
}
