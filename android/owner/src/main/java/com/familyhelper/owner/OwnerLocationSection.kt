package com.familyhelper.owner

import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.osmdroid.config.Configuration
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import java.io.File
import java.text.DateFormat
import java.util.Date

data class LocationPoint(val id: String, val lat: Double?, val lon: Double?, val accuracy: Double?, val fixTime: Long, val recorded: Long, val battery: Int)

@Composable fun OwnerLocationSection(familyId: String, onError: (String) -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val db = FirebaseFirestore.getInstance()
    var enabled by remember(familyId) { mutableStateOf(false) }; var lastSeen by remember(familyId) { mutableStateOf<Timestamp?>(null) }
    var points by remember(familyId) { mutableStateOf(emptyList<LocationPoint>()) }; var alerts by remember(familyId) { mutableStateOf(emptyList<Pair<String, Timestamp?>>()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }; var history by remember { mutableStateOf(false) }; var showMap by remember { mutableStateOf(false) }
    var ringToo by remember { mutableStateOf(true) }; var message by remember(familyId) { mutableStateOf("") }; var decryptError by remember(familyId) { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(5000) } }
    DisposableEffect(familyId) {
        val status = db.document("families/$familyId/locationStatus/current").addSnapshotListener { snap, _ -> enabled = snap?.getBoolean("enabled") == true; lastSeen = snap?.getTimestamp("lastSeen") }
        val cutoff = Timestamp(Date(System.currentTimeMillis() - 24 * 60 * 60 * 1000L))
        val pings = db.collection("families/$familyId/locationPings").whereGreaterThanOrEqualTo("createdAt", cutoff).orderBy("createdAt", Query.Direction.DESCENDING).limit(500).addSnapshotListener { snap, _ ->
            var failed = false
            points = snap?.documents?.mapNotNull { d ->
                try {
                    val item = LocationOwnerCrypto.open(c, familyId, "location", d.id, d.getString("nonce") ?: return@mapNotNull null, d.getString("ciphertext") ?: return@mapNotNull null)
                    val lat = if (item.has("latitude")) item.getDouble("latitude") else null; val lon = if (item.has("longitude")) item.getDouble("longitude") else null
                    if (lat != null && lon != null && (lat !in -90.0..90.0 || lon !in -180.0..180.0)) return@mapNotNull null
                    LocationPoint(d.id, lat, lon, if (item.has("accuracy")) item.optDouble("accuracy") else null, item.optLong("fixTime"), item.optLong("recordedAt"), item.optInt("battery", -1))
                } catch (_: Exception) { failed = true; null }
            } ?: emptyList()
            decryptError = failed
        }
        val sos = db.collection("families/$familyId/sosAlerts").orderBy("createdAt", Query.Direction.DESCENDING).limit(25).addSnapshotListener { snap, _ -> alerts = snap?.documents?.map { it.id to it.getTimestamp("createdAt") } ?: emptyList() }
        onDispose { status.remove(); pings.remove(); sos.remove() }
    }
    val recent = lastSeen?.toDate()?.time?.let { now - it in 0..(8 * 60_000L) } == true
    val visible = points.filter { it.recorded >= now - 24 * 60 * 60 * 1000L }
    val latest = visible.filter { it.lat != null && it.lon != null }.maxByOrNull { it.fixTime }
    val battery = visible.maxByOrNull { it.recorded }?.battery
    HorizontalDivider()
    Text("Location and SOS", style = MaterialTheme.typography.titleLarge)
    Text(if (!recent) "Sharing status is stale or unavailable" else if (enabled) "Location sharing on" else "Location sharing off")
    Text("Last check-in: ${lastSeen?.toDate()?.let { DateFormat.getDateTimeInstance().format(it) } ?: "unknown"}")
    Text("Battery: ${if (battery != null && battery >= 0) "$battery%" else "unknown"}")
    if (decryptError) Text("Some location data could not be decrypted. Check this owner's family key.", color = MaterialTheme.colorScheme.error)
    if (latest == null) Text("No location fix in the last 24 hours.") else {
        Text("Last fix: ${DateFormat.getDateTimeInstance().format(Date(latest.fixTime))} · accuracy ~${latest.accuracy?.toInt() ?: 0} m")
        Text("${latest.lat}, ${latest.lon}")
        TextButton(onClick = { showMap = !showMap }) { Text(if (showMap) "Hide map" else "Show map (downloads map tiles)") }
        if (showMap) { Text("Map tile requests reveal the approximate viewed area to the tile provider.", style = MaterialTheme.typography.bodySmall); PulsingLocationMap(latest) }
    }
    Row { Checkbox(ringToo, { ringToo = it }); Text("Also request a ring (requires separate remote-assistance consent)") }
    Button(enabled = enabled, onClick = { scope.launch {
        try {
            val result = FirebaseFunctions.getInstance().getHttpsCallable("requestLocate").call(mapOf("familyId" to familyId)).await().getData() as? Map<*, *>
            message = if (result?.get("pushed") == true) "Locate requested; waiting for a fresh fix." else "Locate queued, but FCM did not confirm delivery."
            if (ringToo) try { FirebaseFunctions.getInstance().getHttpsCallable("sendAssistCommand").call(mapOf("familyId" to familyId, "kind" to "ring")).await(); message += " Ring requested separately." } catch (_: Exception) { message += " Ring unavailable or not consented." }
        } catch (e: Exception) { onError(e.localizedMessage ?: "Locate request failed") }
    } }) { Text("Find phone") }
    if (message.isNotBlank()) Text(message)
    TextButton(onClick = { history = !history }) { Text(if (history) "Hide location history" else "View location history (last 24 hours)") }
    if (history) visible.filter { it.lat != null && it.lon != null }.sortedByDescending { it.fixTime }.take(100).forEach { point ->
        Text("${DateFormat.getDateTimeInstance().format(Date(point.fixTime))}: ${point.lat}, ${point.lon}", style = MaterialTheme.typography.bodySmall)
    }
    Text("SOS alerts", style = MaterialTheme.typography.titleMedium)
    if (alerts.isEmpty()) Text("No SOS alerts.")
    alerts.forEach { (id, time) -> TextButton(onClick = { c.startActivity(Intent(c, SosDirectionsActivity::class.java).putExtra("familyId", familyId).putExtra("alertId", id)) }) { Text("SOS: ${time?.toDate()?.let { DateFormat.getDateTimeInstance().format(it) } ?: "time pending"} · View directions") } }
}

private class MapParts(val marker: Marker, val circle: Polygon, var locationId: String = "")
@Composable private fun PulsingLocationMap(point: LocationPoint) {
    val c = LocalContext.current
    val transition = rememberInfiniteTransition(label = "location pulse")
    val radius by transition.animateFloat(initialValue = 20f, targetValue = 100f, animationSpec = infiniteRepeatable(tween(1600), RepeatMode.Restart), label = "radius")
    var map by remember { mutableStateOf<MapView?>(null) }
    DisposableEffect(map) { val current = map; current?.onResume(); onDispose { current?.onPause(); current?.onDetach() } }
    AndroidView(modifier = Modifier.fillMaxWidth().height(260.dp), factory = { context ->
        val config = Configuration.getInstance()
        config.setUserAgentValue(context.packageName)
        config.setOsmdroidBasePath(File(context.cacheDir, "osmdroid"))
        config.setOsmdroidTileCache(File(context.cacheDir, "osmdroid/tiles"))
        MapView(context).apply {
            setMultiTouchControls(true); controller.setZoom(15.0)
            val marker = Marker(this).apply { setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); title = "Last reported phone location" }
            val circle = Polygon(this).apply { fillPaint.color = Color.argb(60, 28, 100, 230); outlinePaint.color = Color.argb(150, 28, 100, 230) }
            overlays.add(circle); overlays.add(marker); tag = MapParts(marker, circle); map = this
        }
    }, update = { view ->
        val parts = view.tag as MapParts
        val geo = GeoPoint(point.lat!!, point.lon!!)
        parts.marker.position = geo; parts.circle.points = Polygon.pointsAsCircle(geo, radius.toDouble())
        if (parts.locationId != point.id) { parts.locationId = point.id; view.controller.setCenter(geo) }
        view.invalidate()
    })
    Text("© OpenStreetMap contributors", style = MaterialTheme.typography.bodySmall)
}
