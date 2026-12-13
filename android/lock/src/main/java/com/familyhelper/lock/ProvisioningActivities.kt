package com.familyhelper.lock

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.net.Uri
import android.provider.Settings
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
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class ProvisioningModeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val allowed = intent.getIntegerArrayListExtra(DevicePolicyManager.EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES)
        if (!allowed.isNullOrEmpty() && DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE !in allowed) { setResult(RESULT_CANCELED); finish(); return }
        setResult(RESULT_OK, Intent().putExtra(DevicePolicyManager.EXTRA_PROVISIONING_MODE, DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE))
        finish()
    }
}
class OnboardingActivity : ComponentActivity() {
    private var notificationVersion by mutableIntStateOf(0)
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { notificationVersion++ }
    private val locationPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { notificationVersion++ }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = LockPolicy.prefs(this)
        if (p.getBoolean("ready", false)) { setResult(RESULT_OK); finish(); return }
        @Suppress("DEPRECATION") val extras = intent.getParcelableExtra<PersistableBundle>(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE)
        val initialId = extras?.getString("family_id") ?: p.getString("pendingId", "") ?: ""
        val initialCode = extras?.getString("family_code") ?: p.getString("pendingCode", "") ?: ""
        val initialKey = extras?.getString("family_key") ?: p.getString("key", "") ?: ""
        val initialManager = extras?.getString("manager") ?: p.getString("manager", "Family member") ?: "Family member"
        setContent { MaterialTheme { Setup(initialId, initialCode, initialKey, initialManager, notificationVersion) } }
    }
    @Composable private fun Setup(initialId: String, initialCode: String, initialKey: String, initialManager: String, refresh: Int) {
        var id by remember { mutableStateOf(initialId) }; var code by remember { mutableStateOf(initialCode) }; var key by remember { mutableStateOf(initialKey) }; var manager by remember { mutableStateOf(initialManager) }
        var locationConsent by remember { mutableStateOf(false) }; var inventoryConsent by remember { mutableStateOf(true) }; var understood by remember { mutableStateOf(false) }; var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Family Helper Protection", style = MaterialTheme.typography.headlineMedium)
            Text("This phone is managed by $manager. With your agreement, Family Helper shows a visible protection notification, limits the phone to approved apps, and requires the owner's PIN before Settings, the app drawer or app installs and removals. You can request a change from the notification. Your family member can update the approved apps and PIN. This app does not view your screen or use the camera. Location sharing is separate and optional.")
            Text("This device becomes fully managed during Android setup. If you do not agree, do not continue; remove management by factory resetting the device. A reset erases phone data.")
            if (!LockPolicy.owner(this@OnboardingActivity)) Text("Device Owner is not provisioned. Start again from a factory-reset phone and scan the provisioning QR.", color = MaterialTheme.colorScheme.error)
            OutlinedTextField(id, { id = it.trim() }, label = { Text("Family ID") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(code, { code = it.trim() }, label = { Text("One-time family code") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(key, { key = it.trim() }, label = { Text("Family key from private QR") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(manager, { manager = it.take(80) }, label = { Text("Managed by") }, modifier = Modifier.fillMaxWidth())
            if (Build.VERSION.SDK_INT >= 33) Button(onClick = { notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow visible protection notification") }
            Text(if (NotificationManagerCompat.from(this@OnboardingActivity).areNotificationsEnabled()) "Notifications enabled." else "Enable notifications before continuing.")
            HorizontalDivider()
            Text("Optional location: This lets $manager find your phone if it is lost and see your location for safety. A Family Helper notification is shown while sharing. Android's location indicator appears when location is accessed; the system controls its visibility. You can stop sharing at any time. If your family member opens a map, its provider can learn the approximate area; opening directions sends the location to a maps app.")
            Row { Checkbox(inventoryConsent, { inventoryConsent = it }); Text("I agree that the list of installed app names on this phone is shared with my family member so they can choose which apps I can open. Message, photo and account contents are not shared.") }
            Row { Checkbox(locationConsent, { locationConsent = it }); Text("I separately consent to location sharing. I will start it from the home screen.") }
            if (locationConsent) {
                Button(onClick = { locationPermissions.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) }) { Text("Grant location permission") }
                Text("For background permission on Android 11+, after granting location, open app settings and choose Permissions → Location → Allow all the time if you wish. The sharing service still starts only when you choose it.")
                TextButton(onClick = { try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (_: Exception) { } }) { Text("Open location permission settings") }
            }
            Row { Checkbox(understood, { understood = it }); Text("I understand and agree to this protection.") }
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            Button(enabled = understood && !busy, onClick = {
                if (!LockPolicy.owner(this@OnboardingActivity)) { error = "Device Owner provisioning is required."; return@Button }
                if (!NotificationManagerCompat.from(this@OnboardingActivity).areNotificationsEnabled()) { error = "Please enable notifications."; return@Button }
                if (!id.matches(Regex("[a-f0-9]{32}")) || !code.matches(Regex("[a-f0-9]{32}")) || !key.matches(Regex("[a-f0-9]{64}")) || manager.isBlank()) { error = "Check the family ID, code, key and manager name."; return@Button }
                busy = true
                scope.launch {
                    try {
                        val p = LockPolicy.prefs(this@OnboardingActivity)
                        p.edit().putString("pendingId", id).putString("pendingCode", code).putString("key", key).putString("manager", manager).apply()
                        if (FirebaseAuth.getInstance().currentUser == null) FirebaseAuth.getInstance().signInAnonymously().await()
                        FirebaseFunctions.getInstance().getHttpsCallable("pairDevice").call(mapOf("familyId" to id, "code" to code)).await()
                        p.edit().putString("family", id).putBoolean("consent", true).putBoolean("locationConsent", locationConsent).putBoolean("inventoryConsent", inventoryConsent).apply()
                        LockPolicy.sync(this@OnboardingActivity)
                        LockPolicy.setManagedHome(this@OnboardingActivity)
                        p.edit().putBoolean("ready", true).remove("pendingId").remove("pendingCode").apply()
                        setResult(RESULT_OK); finish()
                    } catch (e: Exception) { error = "Setup could not finish: ${e.localizedMessage}. Check the network, key and pairing code." } finally { busy = false }
                }
            }) { Text("I understand — pair and continue") }
        }
    }
}
