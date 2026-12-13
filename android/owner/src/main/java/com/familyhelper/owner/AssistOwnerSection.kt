package com.familyhelper.owner

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.DateFormat

@Composable fun AssistOwnerSection(familyId: String, approvedApps: List<String>, onError: (String) -> Unit) {
    val scope = rememberCoroutineScope(); val db = FirebaseFirestore.getInstance()
    var selected by remember(familyId) { mutableStateOf("youtube") }; var url by remember(familyId) { mutableStateOf("") }
    var assistEnabled by remember(familyId) { mutableStateOf(false) }; var locked by remember(familyId) { mutableStateOf(false) }; var ringing by remember(familyId) { mutableStateOf(false) }
    var updated by remember(familyId) { mutableStateOf<Timestamp?>(null) }; var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var history by remember(familyId) { mutableStateOf(emptyList<OwnerAssistEntry>()) }; var message by remember(familyId) { mutableStateOf("") }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(5000) } }
    DisposableEffect(familyId) {
        val state = db.document("families/$familyId/assistStatus/current").addSnapshotListener { snap, _ ->
            assistEnabled = snap?.getBoolean("enabled") == true; locked = snap?.getBoolean("deviceLocked") == true; ringing = snap?.getBoolean("ringing") == true; updated = snap?.getTimestamp("updatedAt")
        }
        val commands = db.collection("families/$familyId/assistCommands").orderBy("createdAt", Query.Direction.DESCENDING).limit(50).addSnapshotListener { snap, _ ->
            history = snap?.documents?.map { d -> OwnerAssistEntry(d.id, d.getString("kind") ?: "request", d.getString("state") ?: "queued", d.getString("detail") ?: "", d.getString("appId") ?: "", d.getString("url") ?: "", d.getTimestamp("createdAt"), d.getTimestamp("finishedAt"), d.getTimestamp("expiresAt")) } ?: emptyList()
        }
        onDispose { state.remove(); commands.remove() }
    }
    fun send(kind: String) {
        scope.launch {
            try {
                val data = mutableMapOf<String, Any>("familyId" to familyId, "kind" to kind)
                if (kind == "open_app" || kind == "open_link") {
                    if (!approvedApps.contains(selected)) throw IllegalArgumentException("Choose an approved app and save the policy first.")
                    data["appId"] = selected
                }
                if (kind == "open_link") {
                    val parsed = Uri.parse(url.trim())
                    if (parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrBlank() || !parsed.userInfo.isNullOrBlank() || url.length > 2048) throw IllegalArgumentException("Enter an HTTP or HTTPS link without credentials.")
                    data["url"] = url.trim()
                }
                val result = FirebaseFunctions.getInstance().getHttpsCallable("sendAssistCommand").call(data).await().getData() as? Map<*, *>
                message = if (result?.get("pushed") == true) "Request queued; delivery is not guaranteed." else "Request queued, but FCM did not confirm a push."
            } catch (e: Exception) { onError(e.localizedMessage ?: "Could not send request") }
        }
    }
    val recent = updated?.toDate()?.time?.let { now - it < 2 * 60_000 && now >= it - 60_000 } == true
    HorizontalDivider()
    Text("Remote assistance", style = MaterialTheme.typography.titleLarge)
    Text(if (!recent) "Status stale or unavailable" else if (!assistEnabled) "Remote assistance off" else if (ringing) "Ringing" else if (locked) "Screen locked" else "Keyguard unlocked / idle")
    Text("Status is based on the phone's last report, not a real-time guarantee. The phone user must enable remote assistance.", style = MaterialTheme.typography.bodySmall)
    Text("Choose an approved app (save policy changes first):")
    approvedApps.sortedBy { it.lowercase() }.forEach { app -> Row {
        RadioButton(selected = selected == app, onClick = { selected = app })
        Text(app.removePrefix("pkg:"), modifier = Modifier.padding(top = 12.dp))
    } }
    Button(enabled = assistEnabled, onClick = { send("open_app") }) { Text("Open selected app") }
    OutlinedTextField(url, { url = it }, label = { Text("Paste YouTube or other HTTP(S) link") }, modifier = Modifier.fillMaxWidth())
    Button(enabled = assistEnabled, onClick = { send("open_link") }) { Text("Send link to this phone") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = assistEnabled, onClick = { send("ring") }) { Text("Ring") }
        Button(enabled = assistEnabled, onClick = { send("lock") }) { Text("Lock now") }
    }
    Button(enabled = assistEnabled, onClick = { send("unlock") }) { Text("Request unlock") }
    Text("Android does not permit remote unlocking of a secured system screen. The request only tells the phone user to unlock normally.", style = MaterialTheme.typography.bodySmall)
    if (message.isNotBlank()) Text(message)
    Text("Command history", style = MaterialTheme.typography.titleMedium)
    if (history.isEmpty()) Text("No commands yet.")
    history.forEach { entry ->
        val displayState = if (entry.state == "queued" && entry.expires?.toDate()?.time?.let { it <= now } == true) "expired (not delivered)" else entry.state
        Text("${entry.kind.replace('_', ' ')} · $displayState")
        entry.created?.let { Text("Sent: ${DateFormat.getDateTimeInstance().format(it.toDate())}", style = MaterialTheme.typography.bodySmall) }
        entry.finished?.let { Text("Finished: ${DateFormat.getDateTimeInstance().format(it.toDate())}", style = MaterialTheme.typography.bodySmall) }
        if (entry.app.isNotBlank()) Text("App: ${entry.app}", style = MaterialTheme.typography.bodySmall)
        if (entry.url.isNotBlank()) Text("Link: ${entry.url}", style = MaterialTheme.typography.bodySmall)
        if (entry.detail.isNotBlank()) Text(entry.detail, style = MaterialTheme.typography.bodySmall)
    }
}
private data class OwnerAssistEntry(val id: String, val kind: String, val state: String, val detail: String, val app: String, val url: String, val created: Timestamp?, val finished: Timestamp?, val expires: Timestamp?)
