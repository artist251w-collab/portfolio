package com.familyhelper.lock

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class AssistNoticeActivity : ComponentActivity() {
    private var title by mutableStateOf("Family Helper request")
    private var text by mutableStateOf("Checking the request…")
    private var ringBanner by mutableStateOf(false)
    private var ringVersion by mutableIntStateOf(0)
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { ringVersion++ }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true) // Display the notice; this does not dismiss the system keyguard.
        ContextCompat.registerReceiver(this, receiver, IntentFilter(Assist.CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        ringBanner = intent.getBooleanExtra("ringBanner", false)
        val who = LockPolicy.prefs(this).getString("manager", "Your family member") ?: "Your family member"
        if (ringBanner) { title = "Ringing requested by $who"; text = "You can stop the alarm now."; Toast.makeText(this, title, Toast.LENGTH_LONG).show() }
        setContent { MaterialTheme { Notice(ringVersion) } }
        if (!ringBanner) {
            val id = intent.getStringExtra("commandId") ?: run { finish(); return }
            lifecycleScope.launch { execute(id, who) }
        }
    }
    @Composable private fun Notice(refresh: Int) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(if (ringBanner && !AssistRingService.ringing) "The alarm has stopped." else text)
            if (ringBanner && AssistRingService.ringing) Button(onClick = {
                startService(Intent(this@AssistNoticeActivity, AssistRingService::class.java).setAction(AssistRingService.STOP)); finish()
            }) { Text("Stop ringing") }
            TextButton(onClick = { finish() }) { Text("Close") }
        }
    }
    private suspend fun execute(id: String, who: String) {
        try {
            val doc = Assist.begin(this, id) ?: run { text = "This request is no longer active."; return }
            val kind = doc.getString("kind") ?: ""
            title = "Request from $who"
            text = when (kind) { "open_app" -> "$who is opening an approved app for you."; "open_link" -> "$who is opening a link for you."; "lock" -> "$who requested that this phone be locked."; "unlock" -> "$who requested an unlock. Unlock with your normal device credential."; else -> "Unknown request." }
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
            delay(1200) // Make the notice visible before an action if the OS permits this activity to appear.
            if (!Assist.authorizedFor(this, doc) || !Assist.notificationsReady(this)) { Assist.finish(this, id, "declined", "Remote assistance was disabled before the action."); text = "Remote assistance is off."; return }
            when (kind) {
                "open_app", "open_link" -> {
                    val appId = doc.getString("appId") ?: error("No app was selected")
                    val approved = Assist.approvedIntent(this, appId) ?: error("The app is not currently approved or is unavailable")
                    val pkg = approved.resolveActivity(packageManager)?.packageName ?: error("App unavailable")
                    if (!getSystemService(DevicePolicyManager::class.java).isLockTaskPermitted(pkg)) error("The app is not in the current Lock Task allowlist")
                    val target = if (kind == "open_app") approved else {
                        val raw = doc.getString("url") ?: error("No link")
                        val uri = Uri.parse(raw)
                        if (raw.length > 2048 || uri.scheme !in listOf("http", "https") || uri.host.isNullOrBlank() || !uri.userInfo.isNullOrEmpty()) error("Invalid link")
                        Intent(Intent.ACTION_VIEW, uri).setPackage(pkg).addCategory(Intent.CATEGORY_BROWSABLE).also { if (it.resolveActivity(packageManager) == null) error("The approved app cannot open this link") }
                    }
                    startActivity(target)
                    Assist.finish(this, id, "completed", "Android accepted the launch request; the foreground app is not verified.")
                    NotificationManagerCompat.from(this).cancel(id.hashCode()); finish()
                }
                "lock" -> {
                    if (!LockPolicy.owner(this)) error("Device Owner is unavailable")
                    getSystemService(DevicePolicyManager::class.java).lockNow()
                    Assist.finish(this, id, "completed", "Android accepted lockNow; device lock depends on its configured screen lock.")
                    android.os.Handler(mainLooper).postDelayed({ Assist.publishStatusAsync(applicationContext) }, 1500)
                    finish()
                }
                "unlock" -> {
                    Assist.finish(this, id, "unsupported", "Android does not allow the owner app to unlock the system keyguard. The phone user must unlock normally.")
                    text = "Android does not allow remote unlocking. Please unlock with your normal device credential."
                    Assist.publishStatusAsync(this)
                }
                else -> { Assist.finish(this, id, "failed", "Unsupported action."); text = "Unsupported action." }
            }
        } catch (e: Exception) {
            text = "Could not complete request: ${e.localizedMessage ?: "unknown error"}"
            try { Assist.finish(this, id, "failed", (e.localizedMessage ?: "Action failed").take(250)) } catch (_: Exception) { }
        }
    }
    override fun onDestroy() { unregisterReceiver(receiver); super.onDestroy() }
}
