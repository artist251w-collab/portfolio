package com.familyhelper.owner

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

@Composable fun OwnerLostPhoneSection(family: String, onError: (String) -> Unit) {
    val db = FirebaseFirestore.getInstance(); val scope = rememberCoroutineScope()
    var consent by remember(family) { mutableStateOf(false) }
    var requested by remember(family) { mutableStateOf(false) }
    var stateKnown by remember(family) { mutableStateOf(false) }
    var requestId by remember(family) { mutableStateOf("") }
    var appliedId by remember(family) { mutableStateOf("") }
    var applied by remember(family) { mutableStateOf(false) }
    var appliedDetail by remember(family) { mutableStateOf("") }
    var number by remember(family) { mutableStateOf("") }
    var confirm by remember(family) { mutableStateOf(false) }
    var busy by remember(family) { mutableStateOf(false) }
    var message by remember(family) { mutableStateOf("") }
    DisposableEffect(family) {
        val c = db.document("families/$family/lostConsent/current").addSnapshotListener { s, _ -> consent = s?.getBoolean("enabled") == true }
        val state = db.document("families/$family/lostMode/current").addSnapshotListener { s, error -> stateKnown = error == null && s != null; requested = s?.getBoolean("requested") == true; requestId = s?.getString("requestId") ?: "" }
        val status = db.document("families/$family/lostApplied/current").addSnapshotListener { s, _ -> applied = s?.getBoolean("applied") == true; appliedId = s?.getString("requestId") ?: ""; appliedDetail = s?.getString("detail") ?: "" }
        onDispose { c.remove(); state.remove(); status.remove() }
    }
    fun send(lost: Boolean) {
        busy = true
        scope.launch {
            try {
                val result = FirebaseFunctions.getInstance().getHttpsCallable("setLostPhoneRequest").call(mapOf("familyId" to family, "lost" to lost, "contact" to number)).await().getData() as? Map<*, *>
                message = if (result?.get("pushed") == true) "Request saved; awaiting the phone. Push acceptance is not delivery." else "Request saved, but the phone wake could not be confirmed."
            } catch (e: Exception) { onError(e.localizedMessage ?: "Lost-phone request failed.") }
            finally { busy = false }
        }
    }
    HorizontalDivider()
    Text("Lost phone", style = MaterialTheme.typography.titleLarge)
    Text(if (consent) "The phone has enabled lost-phone requests." else "Lost-phone permission is off or has not been reported by the phone.")
    Text(if (!stateKnown) "Owner request status unavailable" else if (requested) "Owner request: marked lost" else "Owner request: not marked lost")
    Text("Displayed state can be cached or stale. Check the phone’s separate report below.", style = MaterialTheme.typography.bodySmall)
    if (requestId.isNotEmpty()) {
        if (requestId != appliedId) Text("Waiting for the phone to process this request; its actual state is unknown.")
        else Text((if (applied) "Phone reported an applied request. " else "Phone did not report an active lost lock. ") + appliedDetail)
    }
    if (message.isNotEmpty()) Text(message)
    if (stateKnown && !requested) {
        OutlinedTextField(number, { number = it.take(30) }, modifier = Modifier.fillMaxWidth(), label = { Text("Public contact phone number") }, singleLine = true)
        Button(enabled = consent && !busy, onClick = { confirm = true }) { Text("Mark as lost or stolen") }
    } else if (stateKnown) {
        Button(enabled = !busy, onClick = { send(false) }) { Text("Mark as found") }
    }
    Text("Location and ring use the existing separately consented controls below. Lost mode does not start location, screen sharing, or the camera.", style = MaterialTheme.typography.bodySmall)
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Mark this phone lost?") },
        text = { Text("If the phone is online and has opted in, it will be asked to lock and show $number publicly. Android and connectivity can delay or prevent this; it will not unlock remotely. Continue?") },
        confirmButton = { TextButton(onClick = { confirm = false; send(true) }) { Text("Send request") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
}
