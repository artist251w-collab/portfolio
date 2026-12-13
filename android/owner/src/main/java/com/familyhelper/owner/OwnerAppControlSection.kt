package com.familyhelper.owner

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FieldValue
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import java.text.DateFormat
import java.util.Date

/** One installed app as reported by the phone's own package manager. */
private data class InstalledApp(val pkg: String, val label: String, val system: Boolean)

private fun parseInventory(raw: String?): List<InstalledApp> {
    if (raw.isNullOrBlank()) return emptyList()
    return try {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val pkg = item.optString("pkg").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            InstalledApp(pkg, item.optString("label").ifBlank { pkg }, item.optBoolean("system"))
        }
    } catch (_: Exception) { emptyList() }
}

/**
 * Full app control: every app the phone reports installed can be allowed or blocked.
 *
 * The allowlist is the existing `appLock/policy.approved` list, so the phone, the rules and
 * the wake-up push keep working unchanged. Entries are either a friendly id ("whatsapp") or
 * "pkg:<package name>" for anything the owner adds from the inventory.
 */
@Composable
fun OwnerAppControlSection(family: String, approved: List<String>, onApprovedChange: (List<String>) -> Unit, onError: (String) -> Unit) {
    val db = FirebaseFirestore.getInstance()
    val scope = rememberCoroutineScope()
    var inventory by remember(family) { mutableStateOf(emptyList<InstalledApp>()) }
    var updated by remember(family) { mutableStateOf<String?>(null) }
    var query by remember(family) { mutableStateOf("") }
    var systemFilter by remember(family) { mutableStateOf(false) }
    var saved by remember(family) { mutableStateOf("") }
    var busy by remember(family) { mutableStateOf(false) }

    DisposableEffect(family) {
        val listener = db.document("families/$family/appInventory/current").addSnapshotListener { snap, _ ->
            inventory = parseInventory(snap?.getString("apps"))
            updated = (snap?.get("updatedAt") as? com.google.firebase.Timestamp)?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(it.toDate()) }
        }
        onDispose { listener.remove() }
    }

    val allowed = approved.map { it.removePrefix("pkg:") }.toSet()
    val needle = query.trim().lowercase()
    val visible = inventory.filter { app ->
        (systemFilter || !app.system) && (needle.isEmpty() || app.label.lowercase().contains(needle) || app.pkg.contains(needle))
    }

    fun setAllowed(pkg: String, allow: Boolean) {
        val ids = approved.filterNot { it == "pkg:$pkg" }.toMutableList()
        if (allow) ids.add("pkg:$pkg")
        onApprovedChange(ids.distinct())
        saved = ""
    }

    fun save() {
        busy = true
        scope.launch {
            try {
                db.document("families/$family/appLock/policy").update("approved", approved, "updatedAt", FieldValue.serverTimestamp()).await()
                saved = "Saved. The phone applies this the next time it syncs; the wake-up push is best effort."
            } catch (e: Exception) { onError(e.localizedMessage ?: "Could not save the approved list.") } finally { busy = false }
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("App control", style = MaterialTheme.typography.titleLarge)
        Text("Every app the phone reports is listed here. Blocked apps cannot be opened on the phone. The report is only a name, package and system flag: no messages, photos, accounts or usage are read.", style = MaterialTheme.typography.bodySmall)
        Text(
            if (updated == null) "The phone has not reported its apps yet. Its inventory appears after the first sync while online."
            else "Inventory reported at $updated · ${inventory.size} apps · ${allowed.size} allowed",
            style = MaterialTheme.typography.bodySmall
        )
        if (inventory.isNotEmpty()) {
            OutlinedTextField(query, { query = it }, label = { Text("Search apps") }, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(systemFilter, { systemFilter = it })
                Text("Show system apps", style = MaterialTheme.typography.bodySmall)
            }
            if (visible.isEmpty()) Text("No installed app matches that search.", style = MaterialTheme.typography.bodySmall)
            visible.forEach { app ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text(app.pkg, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = allowed.contains(app.pkg), onCheckedChange = { setAllowed(app.pkg, it) })
                }
            }
            Divider()
        }
        Text("Preset shortcuts", style = MaterialTheme.typography.titleSmall)
        Text("These ids map to the apps most families use. They stay available even before the phone reports its list.", style = MaterialTheme.typography.bodySmall)
        Column {
            listOf("whatsapp" to "WhatsApp", "youtube" to "YouTube", "camera" to "Camera", "gallery" to "Gallery", "messages" to "Messages").forEach { (id, label) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = approved.contains(id), onCheckedChange = { on ->
                        onApprovedChange(if (on) (approved + id).distinct() else approved - id)
                        saved = ""
                    })
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Phone (required — cannot be blocked)", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(checked = true, onCheckedChange = null)
            }
        }
        if (saved.isNotEmpty()) Text(saved, style = MaterialTheme.typography.bodySmall)
        Button(enabled = !busy, onClick = { save() }) { Text(if (busy) "Saving…" else "Save approved apps") }
        Text("Blocking Settings, the Play Store or the installer is not offered here: those screens are needed to repair the phone, and blocking them weakens the kiosk instead of protecting it.", style = MaterialTheme.typography.bodySmall)
    }
}
