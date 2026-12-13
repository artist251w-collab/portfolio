package com.familyhelper.owner

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat

/**
 * Read-only viewer. The phone user starts every session by approving Android's own capture dialog;
 * this screen can never start capture, send touch events or read what is typed. Frames are encrypted
 * and decrypted only on this owner phone.
 */
@Composable fun OwnerScreenSection(familyId: String, onError: (String) -> Unit) {
    val c = LocalContext.current
    val db = FirebaseFirestore.getInstance()
    val scope = rememberCoroutineScope()
    var live by remember(familyId) { mutableStateOf(false) }
    var session by remember(familyId) { mutableStateOf("") }
    var started by remember(familyId) { mutableStateOf<Timestamp?>(null) }
    var frame by remember(familyId) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var capturedAt by remember(familyId) { mutableStateOf(0L) }
    var frameError by remember(familyId) { mutableStateOf("") }
    var history by remember(familyId) { mutableStateOf(emptyList<Pair<Timestamp?, String>>()) }
    var message by remember(familyId) { mutableStateOf("") }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(2000) } }
    DisposableEffect(familyId) {
        val sessionReg = db.document("families/$familyId/screenSession/current").addSnapshotListener { snap, _ ->
            live = snap?.getBoolean("active") == true && snap.getString("state") == "live"
            session = snap?.getString("sessionId") ?: ""
            started = snap?.getTimestamp("startedAt")
            if (!live) { frame = null; capturedAt = 0L }
        }
        val frameReg = db.document("families/$familyId/screenFrame/current").addSnapshotListener { snap, _ ->
            val nonce = snap?.getString("nonce") ?: return@addSnapshotListener
            val ciphertext = snap?.getString("ciphertext") ?: return@addSnapshotListener
            val id = snap.getString("sessionId") ?: return@addSnapshotListener
            if (!live || id != session) return@addSnapshotListener
            scope.launch {
                try {
                    val bitmap = withContext(Dispatchers.Default) {
                        val json = LocationOwnerCrypto.open(c, familyId, "screen", id, nonce, ciphertext)
                        val bytes = Base64.decode(json.getString("image"), Base64.NO_WRAP)
                        capturedAt = json.optLong("capturedAt")
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                    if (bitmap != null) { frame = bitmap; frameError = "" } else frameError = "The frame could not be decoded."
                } catch (e: Exception) { frameError = "Could not decrypt this frame: ${e.localizedMessage ?: "unknown error"}" }
            }
        }
        val historyReg = db.collection("families/$familyId/screenHistory").orderBy("endedAt", Query.Direction.DESCENDING).limit(10)
            .addSnapshotListener { snap, _ ->
                history = snap?.documents?.map { (it.getTimestamp("endedAt") ?: it.getTimestamp("startedAt")) to (it.getString("stoppedBy") ?: "unknown") } ?: emptyList()
            }
        onDispose { sessionReg.remove(); frameReg.remove(); historyReg.remove() }
    }
    val age = if (capturedAt == 0L) null else now - capturedAt
    HorizontalDivider()
    Text("Live screen", style = MaterialTheme.typography.titleLarge)
    Text(if (live) "The phone user approved a screen-sharing session." else "No active session. Only the phone user can start one, after its own Android approval prompt.")
    if (live) {
        started?.toDate()?.let { Text("Started ${DateFormat.getDateTimeInstance().format(it)}", style = MaterialTheme.typography.bodySmall) }
        val bitmap = frame
        if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = "Live screen from the family phone", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth())
        else Text(if (frameError.isNotBlank()) frameError else "Waiting for the first encrypted frame…")
        Text(if (age == null) "No frame yet." else if (age > 15_000) "Screen may have stopped updating (last frame ${age / 1000}s ago). Secure or protected screens can appear blank." else "Updated ${age / 1000}s ago. Low-resolution snapshot, not a video stream.", style = MaterialTheme.typography.bodySmall)
        Text("Viewing only. You cannot tap, type or unlock the phone from here. The phone shows a fixed notification with a Stop button, and Android shows its own capture indicator.", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { scope.launch {
            try {
                FirebaseFunctions.getInstance().getHttpsCallable("endScreenSession").call(mapOf("familyId" to familyId)).await()
                message = "End request sent. The phone stops even if it is offline when the request is delivered later."
            } catch (e: Exception) { onError(e.localizedMessage ?: "Could not end the session") }
        } }) { Text("End session") }
        if (message.isNotBlank()) Text(message)
    } else {
        Text("Ask the phone user to open Family Helper and choose 'Ask Android to start sharing'. Neither app can approve Android's dialog remotely.", style = MaterialTheme.typography.bodySmall)
    }
    Text("Session history", style = MaterialTheme.typography.titleMedium)
    if (history.isEmpty()) Text("No completed sessions yet.")
    history.forEach { (at, by) -> Text("${at?.toDate()?.let { DateFormat.getDateTimeInstance().format(it) } ?: "Unknown time"} · ended by $by", style = MaterialTheme.typography.bodySmall) }
}
