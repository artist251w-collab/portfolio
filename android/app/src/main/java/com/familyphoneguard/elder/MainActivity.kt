package com.familyphoneguard.elder

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.UserManager
import android.provider.MediaStore
import android.util.Base64
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.storage.FirebaseStorage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class MainActivity : ComponentActivity() {
    private var lastTouch = System.currentTimeMillis()
    private var refresh by mutableIntStateOf(0)
    private var takeSecurityPhoto by mutableStateOf(false)
    private var activeSecurityProvider: ProcessCameraProvider? = null
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
    private val receiver = object : BroadcastReceiver() { override fun onReceive(context: Context?, intent: Intent?) { refresh++ } }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(this, receiver, IntentFilter("com.familyphoneguard.REFRESH"), ContextCompat.RECEIVER_NOT_EXPORTED)
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("heartbeat", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<HeartbeatWorker>(15, TimeUnit.MINUTES).build())
        lifecycleScope.launch { while (true) { delay(1000); if (Guard.family(this@MainActivity).isNotBlank() && !Guard.prefs(this@MainActivity).getBoolean("locked", false) && System.currentTimeMillis() - lastTouch > 30_000) { Guard.prefs(this@MainActivity).edit().putBoolean("locked", true).apply(); refresh++ }; } }
        setContent { MaterialTheme { if (takeSecurityPhoto) SecurityPhoto { takeSecurityPhoto = false; refresh++ } else Screen(refresh) } }
    }
    override fun onResume() { super.onResume(); lastTouch = System.currentTimeMillis(); if (Guard.family(this).isNotBlank()) startKiosk(); lifecycleScope.launch { try { Guard.heartbeat(this@MainActivity) } catch (_: Exception) {} }; Guard.syncCommands(this); refresh++ }
    override fun onPause() { activeSecurityProvider?.unbindAll(); activeSecurityProvider = null; super.onPause() }
    override fun onDestroy() { unregisterReceiver(receiver); super.onDestroy() }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.pointerCount > 1) { val cancel = MotionEvent.obtain(event); cancel.action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(cancel); cancel.recycle(); return true }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) lastTouch = System.currentTimeMillis()
        return super.dispatchTouchEvent(event)
    }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    private fun pinHash(pin: String, salt: ByteArray): ByteArray = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt, 120000, 256)).encoded
    private fun savePin(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        Guard.prefs(this).edit().putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP)).putString("pin", Base64.encodeToString(pinHash(pin, salt), Base64.NO_WRAP)).apply()
    }
    private fun validPin(pin: String): Boolean = try {
        val p = Guard.prefs(this); val salt = Base64.decode(p.getString("salt", ""), Base64.NO_WRAP)
        MessageDigest.isEqual(pinHash(pin, salt), Base64.decode(p.getString("pin", ""), Base64.NO_WRAP))
    } catch (_: Exception) { false }
    private fun requestPermissions() {
        val list = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (android.os.Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
        permissions.launch(list.toTypedArray())
    }
    private fun intents(): List<Pair<String, Intent>> = listOf(
        "Call" to Intent(Intent.ACTION_DIAL),
        "WhatsApp" to (packageManager.getLaunchIntentForPackage("com.whatsapp") ?: Intent("com.familyphoneguard.MISSING_WHATSAPP")),
        "Camera" to Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
        "Photos" to Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY)
    )
    private fun startKiosk() {
        val dpm = getSystemService(DevicePolicyManager::class.java); val admin = ComponentName(this, AdminReceiver::class.java)
        if (!dpm.isDeviceOwnerApp(packageName)) { toast("This phone must be provisioned as Device Owner first."); return }
        try {
            val allowed = mutableSetOf(packageName)
            val forbidden = setOf("android", "com.android.settings", "com.android.vending", "com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm")
            intents().forEach { (_, intent) -> intent.resolveActivity(packageManager)?.packageName?.let { if (it !in forbidden) allowed.add(it) } }
            dpm.setLockTaskPackages(admin, allowed.toTypedArray())
            dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
            dpm.addUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS)
            dpm.addUserRestriction(admin, UserManager.DISALLOW_UNINSTALL_APPS)
            dpm.addUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
            val filter = IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT) }
            dpm.addPersistentPreferredActivity(admin, filter, ComponentName(this, MainActivity::class.java))
            val manager = getSystemService(android.app.ActivityManager::class.java)
            val wasLocked = manager.lockTaskModeState != android.app.ActivityManager.LOCK_TASK_MODE_NONE
            startLockTask(); if (!wasLocked) Guard.event(this, "settings_change", "Kiosk protection enabled")
        } catch (e: Exception) { toast("Could not start kiosk: ${e.localizedMessage}") }
    }
    @Composable private fun Screen(refreshVersion: Int) {
        val p = Guard.prefs(this); var family by remember { mutableStateOf(Guard.family(this)) }
        var code by remember { mutableStateOf("") }; var pin by remember { mutableStateOf("") }; var consent by remember { mutableStateOf(false) }; var busy by remember { mutableStateOf(false) }; var wrong by remember { mutableIntStateOf(0) }; var lastClick by remember { mutableLongStateOf(0) }
        val scope = rememberCoroutineScope(); val locked = p.getBoolean("locked", false)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Family Phone Guard", style = MaterialTheme.typography.headlineMedium)
            if (family.isBlank()) {
                Text("Setup with your family member. With your consent, a visible front-camera screen can capture a photo after two wrong PINs. No microphone is used. Location is shared only when SOS is pressed.")
                OutlinedTextField(value = code, onValueChange = { code = it.trim() }, label = { Text("Pairing code (family ID:code)") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = pin, onValueChange = { pin = it.filter(Char::isDigit).take(12) }, label = { Text("Choose a 6–12 digit PIN") }, visualTransformation = PasswordVisualTransformation())
                Row { Checkbox(checked = consent, onCheckedChange = { consent = it }); Text("I consent to visible security photos after wrong PIN attempts.") }
                Button(onClick = { requestPermissions() }) { Text("Grant camera, location and notification permissions") }
                Button(enabled = !busy, onClick = {
                    val parts = code.split(":")
                    if (!getSystemService(DevicePolicyManager::class.java).isDeviceOwnerApp(packageName)) { toast("Provision Device Owner before pairing."); return@Button }
                    if (parts.size != 2 || !parts.all { it.matches(Regex("[a-f0-9]{32}")) } || pin.length !in 6..12) { toast("Enter the pairing code and a 6–12 digit PIN."); return@Button }
                    busy = true
                    scope.launch {
                        try {
                            if (FirebaseAuth.getInstance().currentUser == null) FirebaseAuth.getInstance().signInAnonymously().await()
                            FirebaseFunctions.getInstance().getHttpsCallable("pairDevice").call(mapOf("familyId" to parts[0], "code" to parts[1])).await()
                            savePin(pin); p.edit().putString("family", parts[0]).putBoolean("consent", consent).putBoolean("locked", false).apply(); family = parts[0]
                            startKiosk(); try { Guard.heartbeat(this@MainActivity) } catch (_: Exception) { toast("Paired; status check-in will retry later.") }
                        } catch (e: Exception) { toast("Setup failed: ${e.localizedMessage}") } finally { busy = false }
                    }
                }) { Text("Pair and start") }
                Text("Device Owner provisioning must be completed before pairing. Consent is optional; the app works without security photos.")
            } else {
                Text(if (p.getBoolean("consent", false)) "Security photos ON: the camera screen is visible when a photo is taken." else "Security photos OFF.")
                if (p.getBoolean("consent", false)) TextButton(onClick = { p.edit().putBoolean("consent", false).apply(); Guard.event(this@MainActivity, "settings_change", "Security photo consent withdrawn"); refresh++ }) { Text("Withdraw photo consent") }
                if (locked) {
                    Text("Child lock is on. Enter your PIN.")
                    Button(modifier = Modifier.fillMaxWidth().height(64.dp), onClick = { sendSos() }) { Text("SOS", style = MaterialTheme.typography.titleLarge) }
                    OutlinedTextField(value = pin, onValueChange = { pin = it.filter(Char::isDigit).take(12) }, label = { Text("PIN") }, visualTransformation = PasswordVisualTransformation())
                    Button(onClick = {
                        if (System.currentTimeMillis() - lastClick < 1000) return@Button
                        lastClick = System.currentTimeMillis()
                        if (validPin(pin)) { p.edit().putBoolean("locked", false).apply(); wrong = 0; lastTouch = System.currentTimeMillis(); refresh++ }
                        else { wrong++; Guard.event(this@MainActivity, "wrong_pin", "A wrong PIN was entered"); if (wrong >= 2) { wrong = 0; if (p.getBoolean("consent", false)) takeSecurityPhoto = true }; toast("Incorrect PIN") }; pin = ""
                    }) { Text("Unlock") }
                } else {
                    intents().forEach { (label, intent) ->
                        Button(modifier = Modifier.fillMaxWidth().height(64.dp), onClick = {
                            if (System.currentTimeMillis() - lastClick < 1200) return@Button
                            lastClick = System.currentTimeMillis()
                            try { Guard.event(this@MainActivity, "app_opened", "$label opened"); startActivity(intent) } catch (_: Exception) { toast("$label is not available on this phone") }
                        }) { Text(label, style = MaterialTheme.typography.titleLarge) }
                    }
                    Button(modifier = Modifier.fillMaxWidth().height(64.dp), onClick = { sendSos() }) { Text("SOS", style = MaterialTheme.typography.titleLarge) }
                    TextButton(onClick = { startKiosk() }) { Text("Enable kiosk protection") }
                }
            }
        }
    }
    private fun sendSos() {
        // Send immediately; a GPS fix can take a long time or never arrive.
        Guard.event(this, "sos", "SOS pressed; acquiring location if available")
        toast("SOS alert queued")
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        try {
            LocationServices.getFusedLocationProviderClient(this).getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token)
                .addOnSuccessListener { loc -> if (loc != null) Guard.event(this, "sos", "SOS location update", mapOf("latitude" to loc.latitude, "longitude" to loc.longitude)) }
        } catch (_: SecurityException) { }
    }
    @Composable private fun SecurityPhoto(done: () -> Unit) {
        var status by remember { mutableStateOf("Security photo in progress. The front camera is visible.") }
        val ctx = LocalContext.current
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(status, style = MaterialTheme.typography.titleLarge)
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                Text("Camera permission was not granted; no photo was taken.")
            } else {
                AndroidView(modifier = Modifier.fillMaxWidth().height(360.dp), factory = { context ->
                    val view = PreviewView(context); val future = ProcessCameraProvider.getInstance(context)
                    future.addListener({
                        if (!takeSecurityPhoto || !Guard.prefs(context).getBoolean("consent", false) || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                            status = "Photo cancelled; camera screen is not visible."
                            return@addListener
                        }
                        try {
                            val provider = future.get(); activeSecurityProvider = provider; val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                            val capture = ImageCapture.Builder().build(); provider.unbindAll(); provider.bindToLifecycle(this@MainActivity, CameraSelector.DEFAULT_FRONT_CAMERA, preview, capture)
                            view.postDelayed({
                                if (!takeSecurityPhoto || !Guard.prefs(context).getBoolean("consent", false) || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) { provider.unbindAll(); status = "Photo cancelled; camera screen is not visible."; return@postDelayed }
                                val file = File(context.cacheDir, "security-${UUID.randomUUID()}.jpg")
                                capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
                                    override fun onError(exception: ImageCaptureException) { status = "Photo could not be captured."; provider.unbindAll() }
                                    override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                                        provider.unbindAll(); status = "Uploading security photo…"
                                        val path = "families/${Guard.family(context)}/photos/${UUID.randomUUID()}.jpg"
                                        val metadata = com.google.firebase.storage.StorageMetadata.Builder().setContentType("image/jpeg").build()
                                        FirebaseStorage.getInstance().reference.child(path).putFile(Uri.fromFile(file), metadata).addOnSuccessListener { Guard.event(context, "photo", "Security photo captured after wrong PIN attempts", mapOf("photoPath" to path)); file.delete(); status = "Security photo uploaded." }.addOnFailureListener { file.delete(); status = "Photo upload failed." }
                                    }
                                })
                            }, 2000)
                        } catch (_: Exception) { status = "Front camera unavailable; no photo taken." }
                    }, ContextCompat.getMainExecutor(context)); view
                })
            }
            Button(onClick = { activeSecurityProvider?.unbindAll(); activeSecurityProvider = null; done() }) { Text("Done / cancel") }
        }
    }
}
