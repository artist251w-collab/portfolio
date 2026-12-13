package com.familyhelper.lock

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reports which apps are installed on this phone so the owner can allow or block each one.
 *
 * Only what the owner needs to make that decision is published: a label, the package name,
 * whether the app is a system app, and whether it has a launcher entry. App data, usage,
 * accounts, notifications and content are never read. The phone shows a visible line on
 * its own screen saying this list is shared, and the list is removed when the phone is
 * unpaired.
 */
object AppInventory {
    private const val MAX_APPS = 300
    private val packagePattern = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+")

    /**
     * Packages that this prototype deliberately keeps out of the allowlist. Blocking the
     * launcher for these would open Android settings, the installer or the home screen,
     * which weakens the kiosk rather than protecting the phone.
     */
    fun isReserved(context: Context, packageName: String): Boolean {
        val settings = Intent(android.provider.Settings.ACTION_SETTINGS).resolveActivity(context.packageManager)?.packageName
        return packageName == "android" || packageName == "com.android.settings" || packageName == "com.android.vending" ||
            packageName == "com.google.android.packageinstaller" || packageName == "com.android.packageinstaller" ||
            packageName == "com.google.android.permissioncontroller" || packageName == "com.android.permissioncontroller" ||
            packageName == settings || packageName == context.packageName
    }

    /** Installed apps that can actually be opened from a launcher. */
    fun installed(context: Context): List<JSONObject> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION") val activities = pm.queryIntentActivities(launcher, 0)
        val seen = LinkedHashSet<String>()
        val result = ArrayList<JSONObject>()
        for (activity in activities) {
            val info = activity.activityInfo
            val pkg = info?.packageName ?: continue
            if (pkg == context.packageName || isReserved(context, pkg) || !pkg.matches(packagePattern)) continue
            if (!seen.add(pkg)) continue
            val label = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
            val system = try { (pm.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0 } catch (_: Exception) { false }
            // Anything without a visible label is usually a background helper; skip it.
            if (label.isBlank()) continue
            result.add(JSONObject().put("pkg", pkg).put("label", label.take(48)).put("system", system))
            if (result.size >= MAX_APPS) break
        }
        return result.sortedWith(compareBy({ it.optBoolean("system") }, { it.optString("label").lowercase() }))
    }

    /**
     * Publishes the installed-app list to the family document. This is a minimal directory,
     * not a dump of app content. It is used only by the paired owner to choose an allowlist.
     */
    suspend fun publish(context: Context) {
        val family = LockPolicy.family(context)
        if (family.isBlank() || !LockPolicy.prefs(context).getBoolean("consent", false)) return
        if (!LockPolicy.prefs(context).getBoolean("inventoryConsent", false)) return
        val list = JSONArray(installed(context))
        FirebaseFirestore.getInstance().document("families/$family/appInventory/current")
            .set(mapOf("apps" to list.toString(), "count" to list.length(), "updatedAt" to FieldValue.serverTimestamp())).await()
        LockPolicy.prefs(context).edit().putString("inventoryCached", list.toString()).apply()
    }

    /** A small approved-apps snapshot for the phone's own visible status line. */
    fun approvedCount(context: Context): Int = LockPolicy.approvedIds(context).size
}
