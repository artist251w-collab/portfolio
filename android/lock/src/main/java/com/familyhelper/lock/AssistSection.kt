package com.familyhelper.lock

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import java.text.DateFormat
import java.util.UUID

/** The elder controls consent locally. This does not change Device Owner restrictions. */
@Composable fun AssistSection() {
    val c = LocalContext.current; val prefs = LockPolicy.prefs(c); val family = LockPolicy.family(c)
    var enabled by remember { mutableStateOf(Assist.enabled(c)) }
    var explain by remember { mutableStateOf(false) }
    var permissionError by remember { mutableStateOf(false) }
    var events by remember(family) { mutableStateOf(emptyList<AssistEntry>()) }
    var showLog by remember { mutableStateOf(false) }
    DisposableEffect(family) {
        val listener = if (family.isNotBlank()) FirebaseFirestore.getInstance().collection("families/$family/assistCommands").orderBy("createdAt", Query.Direction.DESCENDING).limit(50).addSnapshotListener { snap, _ ->
            events = snap?.documents?.map { d -> AssistEntry(d.id, d.getString("kind") ?: "request", d.getString("state") ?: "queued", d.getString("detail") ?: "", d.getString("appId") ?: "", d.getString("url") ?: "", d.getTimestamp("createdAt")) } ?: emptyList()
        } else null
        onDispose { listener?.remove() }
    }
    HorizontalDivider()
    Text("Remote assistance", style = MaterialTheme.typography.titleMedium)
    Text(if (enabled) "Remote assistance is enabled. Requests are visible and can be stopped." else "Remote assistance is off. The owner cannot perform remote actions.")
    if (enabled) Button(onClick = {
        prefs.edit().putBoolean("remoteAssistConsent", false).putString("assistEpoch", UUID.randomUUID().toString()).apply()
        c.stopService(Intent(c, AssistRingService::class.java)); enabled = false; Assist.publishStatusAsync(c)
    }) { Text("Turn off remote assistance") }
    else Button(onClick = { explain = true }) { Text("Enable remote assistance") }
    TextButton(onClick = { showLog = !showLog }) { Text(if (showLog) "Hide command log" else "View command log") }
    if (showLog) {
        Text("Recent requests", style = MaterialTheme.typography.titleSmall)
        if (events.isEmpty()) Text("No requests yet.")
        events.forEach { entry ->
            Text("${entry.kind.replace('_', ' ')} · ${entry.state}")
            entry.created?.let { Text(DateFormat.getDateTimeInstance().format(it.toDate()), style = MaterialTheme.typography.bodySmall) }
            if (entry.app.isNotBlank()) Text("App: ${entry.app}", style = MaterialTheme.typography.bodySmall)
            if (entry.url.isNotBlank()) Text("Link: ${entry.url}", style = MaterialTheme.typography.bodySmall)
            if (entry.detail.isNotBlank()) Text(entry.detail, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (permissionError) Text("Enable Family Helper notifications and the remote-assistance notification channel before enabling assistance.", color = MaterialTheme.colorScheme.error)
    if (explain) AlertDialog(
        onDismissRequest = { explain = false },
        title = { Text("Allow remote assistance?") },
        text = { Text("Your family member can request that an approved app or link be opened, ring this phone loudly, or lock its screen. A visible notice is shown for requests. Android cannot remotely unlock your secure screen; you must unlock normally. You can turn assistance off here at any time. Your app restrictions and Owner PIN remain unchanged.") },
        confirmButton = { TextButton(onClick = {
            if (Assist.notificationsReady(c)) {
                prefs.edit().putString("assistEpoch", UUID.randomUUID().toString()).putBoolean("remoteAssistConsent", true).apply()
                enabled = true; permissionError = false; Assist.publishStatusAsync(c); explain = false
            } else { permissionError = true; explain = false }
        }) { Text("I agree") } },
        dismissButton = { TextButton(onClick = { explain = false }) { Text("Not now") } }
    )
}
private data class AssistEntry(val id: String, val kind: String, val state: String, val detail: String, val app: String, val url: String, val created: Timestamp?)
