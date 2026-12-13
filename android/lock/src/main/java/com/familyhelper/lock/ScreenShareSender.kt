package com.familyhelper.lock

import android.content.Context
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.tasks.await
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Publish a single encrypted frame for a session the server has verified. The callable only checks
 * that the session is live and that the envelope fits; the image stays encrypted end to end, and the
 * field rules accept the write only from the paired phone. `screenFrame/current` is overwritten so no
 * screen history is stored.
 */
object ScreenShareSender {
    private val inFlight = AtomicBoolean(false)
    suspend fun publish(c: Context, family: String, sessionId: String, nonce: String, ciphertext: String): Boolean {
        if (family.isBlank() || sessionId.isBlank()) return false
        if (!inFlight.compareAndSet(false, true)) return false
        try {
            FirebaseFunctions.getInstance().getHttpsCallable("validateScreenFrame")
                .call(mapOf("familyId" to family, "sessionId" to sessionId, "nonce" to nonce, "ciphertext" to ciphertext)).await()
            FirebaseFirestore.getInstance().document("families/$family/screenFrame/current").set(mapOf(
                "sessionId" to sessionId,
                "nonce" to nonce,
                "ciphertext" to ciphertext,
                "createdAt" to FieldValue.serverTimestamp()
            )).await()
            return true
        } catch (_: Exception) {
            return false
        } finally {
            inFlight.set(false)
        }
    }
}
