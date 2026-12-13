package com.familyhelper.elder

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/** An app/link request cannot execute without the phone user reviewing it here. */
class OpenLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val value = intent.getStringExtra("value") ?: ""
        val kind = intent.getStringExtra("kind") ?: ""
        val session = intent.getStringExtra("session") ?: ""
        if (!ShareService.active || session != ShareService.currentSession) { finish(); return }
        val launch = when (kind) {
            "open_url" -> {
                val uri = runCatching { Uri.parse(value) }.getOrNull()
                if (uri != null && value.length <= 2048 && uri.scheme in listOf("http", "https") && !uri.host.isNullOrBlank()) Intent(Intent.ACTION_VIEW, uri) else null
            }
            "open_app" -> {
                if (value.length <= 255 && value.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+"))) packageManager.getLaunchIntentForPackage(value) else null
            }
            else -> null
        }
        if (launch == null) { Helper.log(this, "Requested app or link is unavailable"); finish(); return }
        AlertDialog.Builder(this).setTitle(if (kind == "open_app") "Family member requests an app" else "Family member requests a link")
            .setMessage("Open this ${if (kind == "open_app") "app package" else "link"}?\n\n$value")
            .setNegativeButton("Decline") { _, _ -> Helper.log(this, "Declined an app or link request"); finish() }
            .setPositiveButton("Open") { _, _ ->
                if (ShareService.active && session == ShareService.currentSession) {
                    try { startActivity(launch); Helper.log(this, "Opened an approved app or link") }
                    catch (_: Exception) { Helper.log(this, "Could not open approved app or link") }
                }
                finish()
            }.setOnCancelListener { finish() }.show()
    }
}
