package com.familyhelper.lock

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import org.json.JSONArray
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@Composable fun LocationSection(onRequestLocation: () -> Unit, onBackgroundSettings: () -> Unit) {
    val c = LocalContext.current; val prefs = LockPolicy.prefs(c)
    var version by remember { mutableIntStateOf(0) }; var agree by remember { mutableStateOf(false) }; var history by remember { mutableStateOf(false) }; var message by remember { mutableStateOf("") }
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { version++ }
        }
        ContextCompat.registerReceiver(c, receiver, IntentFilter(LocationData.CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { c.unregisterReceiver(receiver) }
    }
    val refresh = version
    HorizontalDivider()
    Text("Safety and location", style = MaterialTheme.typography.titleMedium)
    Button(modifier = Modifier.fillMaxWidth().height(68.dp), onClick = {
        message = "Sending SOS…"
        Sos.send(c) { message = it }
    }) { Text("SOS — help needed", style = MaterialTheme.typography.titleLarge) }
    Text("SOS sends an alert immediately and shares a location if one is available, even when continuous location sharing is off. Delivery is not guaranteed; it does not call emergency services.", style = MaterialTheme.typography.bodySmall)
    if (message.isNotEmpty()) Text(message)
    val active = LocationShareService.active; val starting = LocationShareService.starting
    Text(if (active) "Location sharing is on. The Family Helper notification is visible while active." else if (starting) "Connecting location sharing; the notification is shown." else "Continuous location sharing is off.")
    Button(onClick = onRequestLocation) { Text("Grant location permission") }
    val background = ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
    Text(if (background) "Background location permission: allowed." else "Background location is not allowed. For Android 11+, use Settings → Permissions → Location → Allow all the time if desired. Under kiosk protection, Settings requires the Owner PIN.", style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = onBackgroundSettings) { Text("Open app permission settings") }
    if (active || starting) Button(onClick = {
        val next = UUID.randomUUID().toString(); prefs.edit().putBoolean("locationConsent", false).putString("locationEpoch", next).apply()
        c.stopService(Intent(c, LocationShareService::class.java)); LocationData.statusAsync(c, false, next); version++
    }) { Text("Stop location sharing") }
    else Button(onClick = { agree = true }) { Text("Start visible location sharing") }
    TextButton(onClick = { history = !history; version++ }) { Text(if (history) "Hide my location history" else "View my location history") }
    if (history) {
        val array = try { JSONArray(prefs.getString("locationHistory", "[]")) } catch (_: Exception) { JSONArray() }
        var count = 0
        for (i in (array.length() - 1) downTo 0) {
            val item = array.optJSONObject(i) ?: continue
            val timestamp = item.optLong("fixTime")
            if (timestamp < System.currentTimeMillis() - 24 * 60 * 60 * 1000L) continue
            count++
            Text("${DateFormat.getDateTimeInstance().format(Date(timestamp))}: ${item.optDouble("latitude")}, ${item.optDouble("longitude")} (${item.optString("source")})", style = MaterialTheme.typography.bodySmall)
        }
        if (count == 0) Text("No local location history in the last 24 hours.")
        TextButton(onClick = { prefs.edit().remove("locationHistory").apply(); version++ }) { Text("Clear local history") }
        Text("Clearing this local list does not immediately delete encrypted cloud records.", style = MaterialTheme.typography.bodySmall)
    }
    if (agree) AlertDialog(
        onDismissRequest = { agree = false },
        title = { Text("Share your location?") },
        text = { Text("This lets ${prefs.getString("manager", "your family member")} find your phone if it is lost and see your location for safety. Family Helper shows a notification while sharing. Android controls the location indicator. You can stop sharing at any time. Battery level and a location history are also shared. Your family member may choose to use a map service, which can learn the approximate area; choosing directions sends the exact location to a maps app.") },
        confirmButton = { TextButton(onClick = {
            when {
                !LocationData.permission(c) -> message = "Grant location permission first."
                !LocationData.notificationsReady(c) -> message = "Enable Family Helper and location-sharing notifications first."
                !c.getSystemService(LocationManager::class.java).isLocationEnabled -> message = "Turn on Android Location first."
                else -> {
                    val epoch = UUID.randomUUID().toString()
                    prefs.edit().putBoolean("locationConsent", true).putString("locationEpoch", epoch).apply()
                    try { ContextCompat.startForegroundService(c, Intent(c, LocationShareService::class.java).setAction(LocationShareService.START).putExtra("epoch", epoch)); message = "Starting location sharing…" }
                    catch (_: Exception) { prefs.edit().putBoolean("locationConsent", false).apply(); message = "Android could not start location sharing." }
                }
            }
            agree = false; version++
        }) { Text("I agree and start") } },
        dismissButton = { TextButton(onClick = { agree = false }) { Text("Not now") } }
    )
}
