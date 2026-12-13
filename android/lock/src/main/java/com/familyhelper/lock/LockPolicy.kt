package com.familyhelper.lock

import android.app.ActivityManager
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.provider.MediaStore
import android.os.UserManager
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class LockAdminReceiver : DeviceAdminReceiver()
object LockPolicy {
    const val REFRESH = "com.familyhelper.lock.REFRESH"
    fun prefs(c: Context) = EncryptedSharedPreferences.create(c, "family-lock-private", MasterKey.Builder(c).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(), EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    fun admin(c: Context) = ComponentName(c, LockAdminReceiver::class.java)
    fun owner(c: Context) = c.getSystemService(DevicePolicyManager::class.java).isDeviceOwnerApp(c.packageName)
    fun family(c: Context) = prefs(c).getString("family", "") ?: ""
    private val forbidden = setOf("android", "com.android.settings", "com.android.vending", "com.google.android.packageinstaller", "com.android.packageinstaller", "com.google.android.permissioncontroller", "com.android.permissioncontroller")
    private fun safePackage(c: Context, pkg: String): Boolean {
        val settingsPkg = Intent(android.provider.Settings.ACTION_SETTINGS).resolveActivity(c.packageManager)?.packageName
        if (pkg in forbidden || pkg == c.packageName || pkg == settingsPkg) return false
        // An arbitrary custom package must not be a home/app-drawer replacement.
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(pkg)
        @Suppress("DEPRECATION") val homes = c.packageManager.queryIntentActivities(home, 0)
        return homes.isEmpty()
    }
    fun intents(c: Context): List<Pair<String, Intent>> {
        val p = prefs(c); val json = try { JSONArray(p.getString("approved", "[]")) } catch (_: Exception) { JSONArray() }
        val ids = (0 until json.length()).mapNotNull { json.optString(it).takeIf(String::isNotBlank) }.toMutableSet().apply { add("phone") }
        return ids.mapNotNull { id ->
            val intent: Intent? = when (id) {
                "phone" -> Intent(Intent.ACTION_DIAL)
                "whatsapp" -> c.packageManager.getLaunchIntentForPackage("com.whatsapp")
                "youtube" -> c.packageManager.getLaunchIntentForPackage("com.google.android.youtube")
                "camera" -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                "gallery" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY)
                "messages" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING)
                else -> if (id.startsWith("pkg:") && id.removePrefix("pkg:").matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+"))) c.packageManager.getLaunchIntentForPackage(id.removePrefix("pkg:")) else null
            }
            val component = intent?.resolveActivity(c.packageManager)
            if (intent == null || component == null || !safePackage(c, component.packageName)) null
            else label(c, id) to intent.setPackage(component.packageName)
        }.sortedBy { it.first }
    }
    private fun builtInPackage(c: Context, id: String): String? = when (id) {
        "whatsapp" -> "com.whatsapp"; "youtube" -> "com.google.android.youtube"; "phone" -> Intent(Intent.ACTION_DIAL).resolveActivity(c.packageManager)?.packageName
        else -> null
    }
    private fun builtInLaunchable(c: Context, id: String): Boolean = intents(c).any { it.first.equals(id, ignoreCase = true) } || id == "phone"
    private fun packageManagerLaunchable(c: Context, pkg: String): Boolean = c.packageManager.getLaunchIntentForPackage(pkg) != null
    private fun safeApproved(c: Context, id: String): Boolean {
        val pkg = if (id.startsWith("pkg:")) id.removePrefix("pkg:") else builtInPackage(c, id) ?: return false
        return pkg.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+")) && safePackage(c, pkg)
    }
    /** Every normal launchable app on this phone, excluding this app, Settings, stores and installers. */
    fun catalog(c: Context): List<Pair<String, String>> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION") val resolved = c.packageManager.queryIntentActivities(launcher, 0)
        val seen = mutableSetOf<String>()
        return resolved.mapNotNull { item ->
            val pkg = item.activityInfo.packageName
            if (pkg == c.packageName || !seen.add(pkg) || !safePackage(c, pkg)) return@mapNotNull null
            val label = try { item.loadLabel(c.packageManager).toString().take(60) } catch (_: Exception) { pkg }
            "pkg:$pkg" to label
        }.sortedBy { it.second.lowercase() }.take(60)
    }
    suspend fun publishCatalog(c: Context) {
        val id = family(c)
        if (id.isBlank() || !prefs(c).getBoolean("ready", false)) return
        val items = catalog(c).map { mapOf("id" to it.first, "label" to it.second) }
        FirebaseFirestore.getInstance().document("families/$id/appCatalog/current").set(mapOf("apps" to items, "updatedAt" to FieldValue.serverTimestamp())).await()
    }
    fun label(c: Context, id: String): String {
        val catalog = try { JSONObject(prefs(c).getString("catalog", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        return catalog.optString(id).takeIf { it.isNotBlank() } ?: if (id.startsWith("pkg:")) id.removePrefix("pkg:") else id.replaceFirstChar { it.uppercase() }
    }
    fun deviceLaunchers(c: Context): List<Pair<String, Intent>> {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        @Suppress("DEPRECATION") val resolved = c.packageManager.queryIntentActivities(query, 0)
        return resolved.filter { it.activityInfo.packageName != c.packageName }.map { item ->
            val activity = item.activityInfo
            val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(ComponentName(activity.packageName, activity.name))
            item.loadLabel(c.packageManager).toString() to launch
        }
    }
    fun setManagedHome(c: Context) {
        val home = IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT) }
        c.getSystemService(DevicePolicyManager::class.java).addPersistentPreferredActivity(admin(c), home, ComponentName(c, LockActivity::class.java))
    }
    fun applyManagedPolicy(c: Context) {
        if (!owner(c) || !prefs(c).getBoolean("consent", false)) return
        val dpm = c.getSystemService(DevicePolicyManager::class.java); val a = admin(c)
        // NoLockTask access for the catalog packages is not granted: only the approved set may launch.
        val packages = (intents(c).mapNotNull { it.second.resolveActivity(c.packageManager)?.packageName } + c.packageName).distinct()
        dpm.setLockTaskPackages(a, packages.toTypedArray())
        dpm.setLockTaskFeatures(a, DevicePolicyManager.LOCK_TASK_FEATURE_HOME or DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS or DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO)
        dpm.setUninstallBlocked(a, c.packageName, true)
        if (!prefs(c).getBoolean("maintenance", false)) {
            dpm.addUserRestriction(a, UserManager.DISALLOW_INSTALL_APPS)
            dpm.addUserRestriction(a, UserManager.DISALLOW_UNINSTALL_APPS)
        }
        setManagedHome(c)
    }
    fun maintenance(c: Context, on: Boolean) {
        check(owner(c) && prefs(c).getBoolean("consent", false))
        val dpm = c.getSystemService(DevicePolicyManager::class.java); val a = admin(c)
        if (on) { dpm.clearUserRestriction(a, UserManager.DISALLOW_INSTALL_APPS); dpm.clearUserRestriction(a, UserManager.DISALLOW_UNINSTALL_APPS) }
        else { dpm.addUserRestriction(a, UserManager.DISALLOW_INSTALL_APPS); dpm.addUserRestriction(a, UserManager.DISALLOW_UNINSTALL_APPS) }
        prefs(c).edit().putBoolean("maintenance", on).apply()
    }
    fun validPin(c: Context, pin: String): Boolean {
        val p = prefs(c)
        return try {
            val salt = Base64.decode(p.getString("pinSalt", ""), Base64.NO_WRAP); val expected = Base64.decode(p.getString("pinHash", ""), Base64.NO_WRAP)
            val spec = PBEKeySpec(pin.toCharArray(), salt, 120000, 256)
            val actual = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
            salt.size == 16 && expected.size == 32 && MessageDigest.isEqual(actual, expected)
        } catch (_: Exception) { false }
    }
    private fun decodeVerifier(family: String, keyHex: String, nonce: String, ciphertext: String): JSONObject {
        require(keyHex.matches(Regex("[a-f0-9]{64}")))
        val iv = Base64.decode(nonce, Base64.NO_WRAP); require(iv.size == 12)
        val key = keyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD("$family|app-lock-pin|v1".toByteArray())
        val data = JSONObject(String(cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP)), Charsets.UTF_8))
        require(Base64.decode(data.getString("salt"), Base64.NO_WRAP).size == 16 && Base64.decode(data.getString("hash"), Base64.NO_WRAP).size == 32)
        return data
    }
    suspend fun sync(c: Context) {
        val p = prefs(c); val id = family(c)
        if (id.isBlank() || !p.getBoolean("consent", false) || !owner(c)) return
        val doc = FirebaseFirestore.getInstance().document("families/$id/appLock/policy").get(Source.SERVER).await()
        check(doc.exists()) { "Owner policy not available" }
        val nonce = doc.getString("pinNonce") ?: error("Missing encrypted PIN")
        val ciphertext = doc.getString("pinCiphertext") ?: error("Missing encrypted PIN")
        val verifier = decodeVerifier(id, p.getString("key", "") ?: "", nonce, ciphertext)
        val raw = doc.get("approved") as? List<*> ?: error("Missing app list")
        require(raw.size <= 60 && raw.all { it is String && it.length <= 259 })
        // App discovery is the paired owner's list of installed apps; only normal launchable apps that
        // pass the same safety filter as manually entered packages are shown.
        val catalogRaw = doc.get("appCatalog") as? List<*> ?: emptyList<Any>()
        require(catalogRaw.size <= 200)
        val catalog = catalogRaw.mapNotNull { entry ->
            val map = entry as? Map<*, *> ?: return@mapNotNull null
            val id = map["id"] as? String ?: return@mapNotNull null
            val label = (map["label"] as? String)?.take(60) ?: return@mapNotNull null
            val pkg = if (id.startsWith("pkg:")) id.removePrefix("pkg:") else null
            val launchable = if (pkg == null) builtInLaunchable(c, id) else packageManagerLaunchable(c, pkg)
            if (!launchable || !safePackage(c, pkg ?: builtInPackage(c, id) ?: return@mapNotNull null)) null else id to label
        }.distinctBy { it.first }.take(60)
        val allowedIds = catalog.map { it.first }.toSet() + "phone"
        val approved = raw.filterIsInstance<String>().filter { it == "phone" || (it in allowedIds && safeApproved(c, it)) }.toMutableSet().apply { add("phone") }
        val names = JSONObject().put("approved", JSONArray(approved.toList())).put("labels", JSONObject(catalog.toMap()))
        p.edit().putString("pinSalt", verifier.getString("salt")).putString("pinHash", verifier.getString("hash")).putString("approved", names.getString("approved")).putString("catalog", names.getString("labels")).apply()
        // During setup, Android must finish the provisioning wizard before kiosk policy is applied.
        if (p.getBoolean("ready", false)) { applyManagedPolicy(c); try { reportStatus(c) } catch (_: Exception) { /* Status will retry on the next sync. */ } }
        c.sendBroadcast(Intent(REFRESH).setPackage(c.packageName))
    }
    suspend fun reportStatus(c: Context) {
        val id = family(c); if (id.isBlank()) return
        val isProtected = !prefs(c).getBoolean("maintenance", false) && c.getSystemService(ActivityManager::class.java).lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
        val token = FirebaseMessaging.getInstance().token.await()
        FirebaseFirestore.getInstance().document("families/$id/lockStatus/current").set(mapOf("protected" to isProtected, "lastSeen" to FieldValue.serverTimestamp(), "deviceToken" to token, "manager" to (prefs(c).getString("manager", "Family member") ?: "Family member").take(80))).await()
    }
    fun event(c: Context, type: String, message: String) {
        val id = family(c); if (id.isBlank()) return
        FirebaseFirestore.getInstance().collection("families/$id/events").add(mapOf("type" to type, "message" to message, "createdAt" to FieldValue.serverTimestamp()))
    }
}
