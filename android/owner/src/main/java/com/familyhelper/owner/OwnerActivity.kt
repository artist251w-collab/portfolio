package com.familyhelper.owner

import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val defaults = listOf("phone", "whatsapp", "youtube", "camera", "gallery", "messages")
class OwnerActivity : ComponentActivity() {
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { MaterialTheme { App() } }
    }
    @Composable private fun App() {
        val auth = FirebaseAuth.getInstance(); val db = FirebaseFirestore.getInstance()
        var uid by remember { mutableStateOf(auth.currentUser?.uid) }; var email by remember { mutableStateOf("") }; var password by remember { mutableStateOf("") }
        var families by remember { mutableStateOf(emptyList<String>()) }; var selected by remember { mutableStateOf<String?>(null) }
        var error by remember { mutableStateOf("") }; val scope = rememberCoroutineScope()
        DisposableEffect(Unit) {
            val listener = FirebaseAuth.AuthStateListener { uid = it.currentUser?.uid; if (uid == null) selected = null }
            auth.addAuthStateListener(listener); OwnerTokenWorker.enqueue(this@OwnerActivity); onDispose { auth.removeAuthStateListener(listener) }
        }
        DisposableEffect(uid) {
            val user = uid
            val reg = if (user != null) db.collection("families").whereEqualTo("ownerUid", user).addSnapshotListener { snap, e -> if (e != null) error = e.localizedMessage ?: "Could not load families" else families = snap?.documents?.map { it.id } ?: emptyList() } else null
            onDispose { reg?.remove() }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Family Helper Owner", style = MaterialTheme.typography.headlineMedium)
            if (selected == null) {
                Text("Help your family stay connected, with their permission.", style = MaterialTheme.typography.bodyLarge)
                Text("Prototype: live screen viewing is view-only; remote control, typing and identification photos are not available in this Android app yet.", style = MaterialTheme.typography.bodySmall)
            }
            if (error.isNotEmpty()) { Text(error, color = MaterialTheme.colorScheme.error); TextButton(onClick = { error = "" }) { Text("Dismiss") } }
            if (uid == null) {
                OutlinedTextField(email, { email = it.trim() }, label = { Text("Email") })
                OutlinedTextField(password, { password = it }, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { scope.launch { try { auth.signInWithEmailAndPassword(email, password).await() } catch (e: Exception) { error = e.localizedMessage ?: "Sign in failed" } } }) { Text("Sign in") }
                    Button(onClick = { scope.launch { try { auth.createUserWithEmailAndPassword(email, password).await() } catch (e: Exception) { error = e.localizedMessage ?: "Account creation failed" } } }) { Text("Create account") }
                }
            } else if (selected == null) {
                Text("Family phones", style = MaterialTheme.typography.titleLarge)
                if (families.isEmpty()) Text("No family phones yet.")
                families.forEach { family -> FamilyRow(family) { selected = family } }
                Button(onClick = { scope.launch {
                    try {
                        val result = FirebaseFunctions.getInstance().getHttpsCallable("createFamily").call().await().getData() as Map<*, *>
                        val id = result["familyId"] as String
                        OwnerCrypto.createKey(this@OwnerActivity, uid!!, id)
                        OwnerTokenWorker.enqueue(this@OwnerActivity); selected = id
                    } catch (e: Exception) { error = e.localizedMessage ?: "Could not create family" }
                } }) { Text("Create a family phone") }
                TextButton(onClick = { auth.signOut() }) { Text("Sign out") }
            } else {
                TextButton(onClick = { selected = null }) { Text("← All family phones") }
                FamilyEditor(selected!!, uid!!, onError = { error = it })
            }
        }
    }
    @Composable private fun FamilyRow(id: String, select: () -> Unit) {
        var lastSeen by remember(id) { mutableStateOf<Long?>(null) }; var isProtected by remember(id) { mutableStateOf(false) }; var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(30_000) } }
        DisposableEffect(id) {
            val reg = FirebaseFirestore.getInstance().document("families/$id/lockStatus/current").addSnapshotListener { snap, _ ->
                val d = snap?.data
                lastSeen = (d?.get("lastSeen") as? com.google.firebase.Timestamp)?.toDate()?.time
                isProtected = d?.get("protected") == true
            }
            onDispose { reg.remove() }
        }
        val age = lastSeen
        val label = if (age == null) "Not paired / no status" else if (now - age > 30 * 60_000) "Status stale" else if (isProtected) "Protected" else "Protection off"
        OutlinedButton(onClick = select, modifier = Modifier.fillMaxWidth()) { Text("${id.take(8)}…  ·  $label") }
    }
    @Composable private fun FamilyEditor(id: String, uid: String, onError: (String) -> Unit) {
        val db = FirebaseFirestore.getInstance(); val scope = rememberCoroutineScope()
        var approved by remember(id) { mutableStateOf(defaults) }; var pin by remember(id) { mutableStateOf("") }; var confirm by remember(id) { mutableStateOf("") }
        var existingNonce by remember(id) { mutableStateOf<String?>(null) }; var existingCipher by remember(id) { mutableStateOf<String?>(null) }
        var loaded by remember(id) { mutableStateOf(false) }; var saving by remember(id) { mutableStateOf(false) }
        var custom by remember(id) { mutableStateOf("") }; var apkUrl by remember(id) { mutableStateOf("") }; var checksum by remember(id) { mutableStateOf("") }; var manager by remember(id) { mutableStateOf("Family member") }
        var qr by remember(id) { mutableStateOf<Bitmap?>(null) }; var pairingDetails by remember(id) { mutableStateOf("") }; var showSecrets by remember(id) { mutableStateOf(false) }; var message by remember(id) { mutableStateOf("") }
        var requests by remember(id) { mutableStateOf(emptyList<Pair<String, String>>()) }
        var catalog by remember(id) { mutableStateOf(emptyMap<String, String>()) }
        var showAll by remember(id) { mutableStateOf(false) }
        LaunchedEffect(id) {
            try {
                val doc = db.document("families/$id/appLock/policy").get().await()
                if (doc.exists()) { approved = (((doc.get("approved") as? List<*>)?.filterIsInstance<String>() ?: defaults) + "phone").distinct(); existingNonce = doc.getString("pinNonce"); existingCipher = doc.getString("pinCiphertext") }
                loaded = true
                val token = FirebaseMessaging.getInstance().token.await()
                FirebaseFunctions.getInstance().getHttpsCallable("registerOwner").call(mapOf("familyId" to id, "token" to token)).await()
            } catch (e: Exception) { onError(e.localizedMessage ?: "Could not load family") }
        }
        DisposableEffect(id) {
            val listener = db.collection("families/$id/lockRequests").addSnapshotListener { snap, _ -> requests = snap?.documents?.map { it.id to (it.getString("decision") ?: "pending") } ?: emptyList() }
            val catalogListener = db.document("families/$id/appCatalog/current").addSnapshotListener { snap, _ ->
                catalog = (snap?.get("apps") as? List<*>)?.mapNotNull { entry ->
                    val map = entry as? Map<*, *> ?: return@mapNotNull null
                    val appId = map["id"] as? String ?: return@mapNotNull null
                    appId to ((map["label"] as? String)?.take(60) ?: appId.removePrefix("pkg:"))
                }?.toMap() ?: emptyMap()
            }
            onDispose { listener.remove(); catalogListener.remove() }
        }
        suspend fun savePolicy(): Boolean {
            if (!loaded) return false
            val submittedPin = pin
            val newPin = submittedPin.isNotEmpty()
            if ((newPin && (!submittedPin.matches(Regex("[0-9]{6}")) || submittedPin != confirm)) || (!newPin && (existingNonce == null || existingCipher == null))) { onError("Enter and confirm a 6-digit PIN."); return false }
            if (approved.size > 60) { onError("Use at most 60 approved app entries."); return false }
            val key = OwnerCrypto.getKey(this@OwnerActivity, uid, id)
            if (newPin && key == null) { onError("This owner's local family key is missing. Recovery/re-enrollment is required."); return false }
            val pair: Pair<String, String> = if (newPin) withContext(Dispatchers.Default) { OwnerCrypto.sealPin(submittedPin, key!!, id) } else (existingNonce!! to existingCipher!!)
            val catalogEntries = catalog.filterKeys { it.startsWith("pkg:") }.map { (appId, labelText) -> mapOf("id" to appId, "label" to labelText) }
            db.document("families/$id/appLock/policy").set(mapOf("approved" to approved, "appCatalog" to catalogEntries, "pinNonce" to pair.first, "pinCiphertext" to pair.second, "updatedAt" to FieldValue.serverTimestamp())).await()
            existingNonce = pair.first; existingCipher = pair.second; if (pin == submittedPin) { pin = ""; confirm = "" }; return true
        }
        Text("Family ${id.take(8)}…", style = MaterialTheme.typography.titleLarge)
        FamilyRow(id) { }
        Text("Location and assistance are available only with the phone user's separate consent. Phone status can be delayed or unavailable.", style = MaterialTheme.typography.bodySmall)
        OwnerScreenSection(id, onError)
        OwnerLocationSection(id, onError)
        OwnerLostPhoneSection(id, onError)
        AssistOwnerSection(id, approved, onError)
        HorizontalDivider()
        Text("Phone protection settings", style = MaterialTheme.typography.titleLarge)
        Text("Approved apps", style = MaterialTheme.typography.titleMedium)
        Text("Apps come from the phone's own list of installed apps. Settings, Play Store, installers and permission screens are always excluded so the removal protection is not weakened.", style = MaterialTheme.typography.bodySmall)
        Text("The phone publishes up to 60 ordinary launchable apps; the approved list is capped at 60.", style = MaterialTheme.typography.bodySmall)
        defaults.forEach { app -> Row { Checkbox(approved.contains(app), { checked -> approved = if (checked) (approved + app).distinct() else approved - app }, enabled = app != "phone"); Text(app.replaceFirstChar { it.uppercase() } + if (app == "phone") " (required)" else "") } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showAll = !showAll }) { Text(if (showAll) "Hide installed apps" else "Choose from installed apps (${catalog.size})") }
            TextButton(onClick = { approved = approved.filter { it == "phone" } + catalog.keys.filter { approved.contains(it) } }) { Text("Keep selected") }
        }
        if (showAll) {
            if (catalog.isEmpty()) Text("No app list from the phone yet. Open Family Helper on the phone once while it is online.")
            catalog.entries.sortedBy { it.value.lowercase() }.forEach { (appId, labelText) -> Row { Checkbox(approved.contains(appId), { checked -> approved = if (checked) (approved + appId).distinct() else approved - appId }); Text(labelText, modifier = Modifier.weight(1f)) } }
        }
        approved.filter { it.startsWith("pkg:") }.forEach { app -> Row { Text(catalog[app] ?: app.removePrefix("pkg:"), modifier = Modifier.weight(1f)); TextButton(onClick = { approved = approved - app }) { Text("Remove") } } }
        OutlinedTextField(custom, { custom = it.trim() }, label = { Text("Or type an Android package name") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            if (custom.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+")) && custom.length <= 255) { approved = (approved + "pkg:$custom").distinct(); custom = "" } else onError("Enter a valid Android package name.")
        }) { Text("Add typed app") }
        Text("Owner PIN", style = MaterialTheme.typography.titleMedium)
        Text("Enter a new 6-digit PIN to set or change it; leave blank to keep the current PIN.")
        OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(6) }, enabled = !saving, label = { Text("New PIN") }, visualTransformation = PasswordVisualTransformation())
        OutlinedTextField(confirm, { confirm = it.filter(Char::isDigit).take(6) }, enabled = !saving, label = { Text("Confirm PIN") }, visualTransformation = PasswordVisualTransformation())
        Button(enabled = loaded && !saving, onClick = { saving = true; scope.launch { try { if (savePolicy()) message = "Policy saved. Phone sync is best effort." } catch (e: Exception) { onError(e.localizedMessage ?: "Save failed") } finally { saving = false } } }) { Text("Save policy and PIN") }
        if (message.isNotEmpty()) Text(message)
        HorizontalDivider()
        Text("Provision a new managed phone", style = MaterialTheme.typography.titleMedium)
        Text("Generate a new one-time code after saving the policy. Scan this QR during a freshly reset phone's Android setup. Keep it private: it contains the pairing code and family key.")
        OutlinedTextField(manager, { manager = it.take(80) }, label = { Text("Manager name shown on phone") })
        OutlinedTextField(apkUrl, { apkUrl = it.trim() }, label = { Text("Public HTTPS URL to signed lock APK") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(checksum, { checksum = it.trim() }, label = { Text("APK SHA-256 base64url checksum") }, modifier = Modifier.fillMaxWidth())
        Button(enabled = loaded && !saving, onClick = { saving = true; scope.launch {
            try {
                val uri = Uri.parse(apkUrl)
                if (uri.scheme != "https" || uri.host.isNullOrBlank() || !checksum.matches(Regex("[A-Za-z0-9_-]{43}")) || manager.isBlank()) throw IllegalArgumentException("Enter an HTTPS APK URL, a 43-character base64url SHA-256 checksum, and manager name.")
                val key = OwnerCrypto.getKey(this@OwnerActivity, uid, id) ?: throw IllegalStateException("Family key not available on this owner phone.")
                if (!savePolicy()) return@launch
                val result = FirebaseFunctions.getInstance().getHttpsCallable("issuePairingCode").call(mapOf("familyId" to id)).await().getData() as Map<*, *>
                val code = result["code"] as String
                pairingDetails = "Family ID: $id\nOne-time code: $code\nFamily key: $key"; showSecrets = false
                val extras = JSONObject().put("family_id", id).put("family_code", code).put("family_key", key).put("manager", manager)
                val provision = JSONObject().put("android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME", "com.familyhelper.lock/.LockAdminReceiver")
                    .put("android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION", apkUrl)
                    .put("android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM", checksum)
                    .put("android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED", true)
                    .put("android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE", extras).toString()
                qr = withContext(Dispatchers.Default) {
                    val bits = QRCodeWriter().encode(provision, BarcodeFormat.QR_CODE, 900, 900, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
                    Bitmap.createBitmap(bits.width, bits.height, Bitmap.Config.ARGB_8888).also { image -> for (y in 0 until bits.height) for (x in 0 until bits.width) image.setPixel(x, y, if (bits[x, y]) Color.BLACK else Color.WHITE) }
                }
                message = "QR ready. Pairing code expires in 15 minutes."
            } catch (e: Exception) { onError(e.localizedMessage ?: "Could not create QR") } finally { saving = false }
        } }) { Text("Create provisioning QR") }
        qr?.let { Image(it.asImageBitmap(), contentDescription = "Private Android provisioning QR", modifier = Modifier.fillMaxWidth().height(320.dp)); TextButton(onClick = { showSecrets = !showSecrets }) { Text(if (showSecrets) "Hide sensitive provisioning details" else "Show sensitive provisioning details") }; if (showSecrets) Text(pairingDetails) }
        HorizontalDivider()
        Text("Change requests", style = MaterialTheme.typography.titleMedium)
        val pending = requests.filter { it.second == "pending" }
        if (pending.isEmpty()) Text("No pending requests.")
        pending.forEach { (request, _) -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Change requested", Modifier.weight(1f))
            listOf("approved", "denied").forEach { decision -> TextButton(onClick = { scope.launch { try { db.document("families/$id/lockRequests/$request").update(mapOf("decision" to decision, "resolvedAt" to FieldValue.serverTimestamp())).await() } catch (e: Exception) { onError(e.localizedMessage ?: "Could not respond") } } }) { Text(if (decision == "approved") "Approve" else "Deny") } }
        } }
        Text("A response notifies the phone but does not bypass the Owner PIN.")
    }
}
