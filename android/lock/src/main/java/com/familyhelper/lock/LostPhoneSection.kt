package com.familyhelper.lock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.google.firebase.firestore.FirebaseFirestore

@Composable fun LostPhoneSection() {
    val c = LocalContext.current
    val family = LockPolicy.family(c)
    var refresh by remember { mutableIntStateOf(0) }
    var explain by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf("") }
    var requested by remember { mutableStateOf(false) }
    DisposableEffect(family) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { refresh++ }
        }
        ContextCompat.registerReceiver(c, receiver, IntentFilter(LostPhone.CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        val reg = if (family.isNotBlank()) FirebaseFirestore.getInstance().document("families/$family/lostMode/current").addSnapshotListener { snap, error ->
            if (error == null && snap != null && snap.exists()) { requested = snap.getBoolean("requested") == true; LostPhone.enqueue(c) }
        } else null
        onDispose { reg?.remove(); c.unregisterReceiver(receiver) }
    }
    val redraw = refresh
    val enabled = LostPhone.enabled(c)
    HorizontalDivider()
    Text("Lost-phone requests", style = MaterialTheme.typography.titleMedium)
    Text(if (enabled) "Allowed: your family member may request a lock and a public contact message if this phone is lost." else "Not allowed: lost-phone requests are off.")
    if (requested) Text("The owner has marked this phone lost; the request may still be pending or may have been declined on this device.")
    if (enabled) Button(onClick = { detail = LostPhone.disable(c); refresh++ }) { Text("Turn off lost-phone requests") }
    else Button(onClick = { explain = true }) { Text("Allow lost-phone requests") }
    if (detail.isNotBlank()) Text(detail)
    if (explain) AlertDialog(
        onDismissRequest = { explain = false },
        title = { Text("Allow lost-phone lock?") },
        text = { Text("If your phone is lost, your family member can ask Android to lock it and display a contact number publicly on the lock screen. A Family Helper notification will be shown. You can turn this permission off here at any time; unlocking still uses your normal screen lock. This permission does not enable screen viewing, remote control, camera access or automatic location sharing.") },
        confirmButton = { TextButton(onClick = {
            if (LostPhone.notificationsReady(c)) {
                detail = if (LostPhone.enable(c)) "Lost-phone requests allowed." else "Could not save permission. Check phone storage and try again."
                refresh++
            } else detail = "Enable Family Helper and lost-phone notifications first."
            explain = false
        }) { Text("I agree") } },
        dismissButton = { TextButton(onClick = { explain = false }) { Text("Not now") } }
    )
}
