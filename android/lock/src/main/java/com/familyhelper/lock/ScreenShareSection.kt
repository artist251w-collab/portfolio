package com.familyhelper.lock

import android.app.Activity
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import java.text.DateFormat

/**
 * Elder-side control. Consent here only allows the owner to *ask*; Android still shows its own
 * capture dialog for every session and nothing is shared until the phone user accepts it.
 */
@Composable fun ScreenShareSection() {
    val c = LocalContext.current
    val family = LockPolicy.family(c)
    var refresh by remember { mutableIntStateOf(0) }
    var explain by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var events by remember(family) { mutableStateOf(emptyList<Pair<String, Timestamp?>>()) }
    val enabled = ScreenShare.enabled(c)
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = android.content.Intent(c, ScreenShareService::class.java)
                .setAction(ScreenShare.START).putExtra("result", result.resultCode).putExtra("projection", result.data)
            try { ContextCompat.startForegroundService(c, intent); message = "Starting the session…" }
            catch (e: Exception) { ScreenShare.recordDenied(c); message = "Android could not start the sharing service." }
        } else {
            ScreenShare.recordDenied(c)
            message = "Sharing was not approved. Nothing is being shared."
        }
        refresh++
    }
    DisposableEffect(family, refresh) {
        val reg = if (family.isNotBlank()) FirebaseFirestore.getInstance().collection("families/$family/screenEvents")
            .orderBy("createdAt", Query.Direction.DESCENDING).limit(20).addSnapshotListener { snap, _ ->
                events = snap?.documents?.map { (it.getString("message") ?: it.getString("type") ?: "") to it.getTimestamp("createdAt") } ?: emptyList()
            } else null
        onDispose { reg?.remove() }
    }
    HorizontalDivider()
    Text("Screen sharing", style = MaterialTheme.typography.titleMedium)
    Text(if (enabled) "Allowed. Your family member can ask to view your screen, but Android's approval screen appears every time and you can refuse." else "Not allowed. Your family member cannot ask to view your screen.")
    Text("This adds viewing only. There is no remote touch, typing or keystroke recording.", style = MaterialTheme.typography.bodySmall)
    when {
        ScreenShare.active -> {
            Text("● Sharing now with ${ScreenShare.managerName(c)}. The notification and Android's capture indicator stay visible.", color = MaterialTheme.colorScheme.error)
            Button(onClick = { ScreenShare.requestStop(c); message = "Stopping…"; refresh++ }) { Text("Stop sharing now") }
        }
        else -> {
            Button(enabled = enabled, onClick = { explain = true }) { Text("Ask Android to start sharing") }
            Text("Starting requires your approval in Android's screen-capture dialog each time. You can also tap Stop in the ongoing notification.", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (enabled) Button(onClick = { ScreenShare.setConsent(c, false); message = "Screen sharing permission turned off."; refresh++ }) { Text("Never allow screen sharing") }
    else Button(onClick = { explain = true }) { Text("Allow screen sharing") }
    if (message.isNotBlank()) Text(message)
    TextButton(onClick = { refresh++ }) { Text("Refresh") }
    Text("Session log on this phone", style = MaterialTheme.typography.titleSmall)
    if (events.isEmpty()) Text("No screen-sharing sessions yet.", style = MaterialTheme.typography.bodySmall)
    events.forEach { (text, at) -> Text((at?.toDate()?.let { DateFormat.getDateTimeInstance().format(it) + " · " } ?: "") + text, style = MaterialTheme.typography.bodySmall) }
    if (explain) AlertDialog(
        onDismissRequest = { explain = false },
        title = { Text("Allow screen sharing?") },
        text = { Text("While a session is active, ${ScreenShare.managerName(c)} can see this phone's screen. Every session starts with Android's own approval screen, which you can refuse. During a session a fixed notification and Android's capture indicator stay visible, and a Stop button ends sharing immediately. Sessions end automatically after 30 minutes. Only you can start a session on this phone. This does not allow remote tapping, typing or reading of what you type.") },
        confirmButton = { TextButton(onClick = {
            explain = false
            if (!ScreenShare.notificationsReady(c)) { message = "Allow notifications first; the sharing notice must be visible."; return@TextButton }
            if (!ScreenShare.consent(c)) ScreenShare.setConsent(c, true)
            try { capture.launch(c.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()) }
            catch (_: Exception) { message = "Android did not open the capture dialog." }
        }) { Text("Continue to Android's dialog") } },
        dismissButton = { TextButton(onClick = { explain = false }) { Text("Not now") } }
    )
}
