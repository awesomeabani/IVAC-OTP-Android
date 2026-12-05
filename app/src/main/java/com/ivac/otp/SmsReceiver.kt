package com.ivac.otp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.*
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isEmpty()) return

        val sender = messages.first().originatingAddress?.trim().orEmpty()
        val body = messages.joinToString("") { it.messageBody.orEmpty() }

        val normalizedSender = sender.filter { it.isLetterOrDigit() }.lowercase()
        if (normalizedSender != "ivacbd") return

        val otp = extractOtp(body) ?: return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                sendOnce(context, otp)
            } catch (e: Exception) {
                Log.e("IVACOTP", "OTP relay failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private fun extractOtp(body: String): String? {
        val lower = body.lowercase()
        if (!lower.contains("for security") ||
            !lower.contains("the following sequence when prompted")) return null

        val words = Regex(
            "(?i)(zero|one|two|three|four|five|six|seven|eight|nine)(?:[_\\s-]+(zero|one|two|three|four|five|six|seven|eight|nine)){5}"
        ).find(body)?.value ?: return null

        val map = mapOf(
            "zero" to '0', "one" to '1', "two" to '2',
            "three" to '3', "four" to '4', "five" to '5',
            "six" to '6', "seven" to '7', "eight" to '8',
            "nine" to '9'
        )

        val parts = words.lowercase().split(Regex("[_\\s-]+"))
        if (parts.size != 6) return null

        val result = parts.map { map[it] ?: return null }.joinToString("")
        return result.takeIf { it.matches(Regex("\\d{6}")) }
    }

    private fun securePrefs(context: Context) = EncryptedSharedPreferences.create(
        context, "ivac_secure_settings",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private fun sendOnce(context: Context, otp: String) {
        val p = securePrefs(context)
        val url = p.getString("worker_url", null) ?: return
        val token = p.getString("bridge_token", null) ?: return

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(otp.toByteArray())
            .joinToString("") { "%02x".format(it) }

        val now = System.currentTimeMillis()
        val old = p.getString("sent_hashes", "")!!.split(",")
            .filter { it.contains(":") }

        val fresh = old.filter {
            now - (it.substringAfter(":").toLongOrNull() ?: 0L) < 10 * 60 * 1000
        }

        if (fresh.any { it.substringBefore(":") == digest }) return

        val conn = URL("$url/push").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")

            val payload = JSONObject().put("otp", otp).toString().toByteArray()
            conn.outputStream.use { it.write(payload) }

            val code = conn.responseCode
            if (code in 200..299 || code == 409) {
                val updated = (fresh + "$digest:$now").takeLast(50).joinToString(",")
                p.edit().putString("sent_hashes", updated).apply()
            } else {
                Log.w("IVACOTP", "Worker returned HTTP $code")
            }
        } finally {
            conn.disconnect()
        }
    }
}
