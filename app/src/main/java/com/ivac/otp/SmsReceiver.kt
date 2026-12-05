
package com.ivac.otp

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject

class SmsReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "IVACOTP"
        private const val CHANNEL_ID = "ivac_bridge_notifications"
    }

    override fun onReceive(context: Context, intent: Intent) {

        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isEmpty()) return

        val sender = messages.first().originatingAddress?.trim().orEmpty()
        val body = messages.joinToString("") { it.messageBody.orEmpty() }

        val normalizedSender = sender
            .filter { it.isLetterOrDigit() }
            .lowercase()

        if (normalizedSender != "ivacbd") {
            Log.d(TAG, "SMS ignored: sender not matched")
            return
        }

        val otp = extractOtp(body)

        if (otp == null) {
            Log.w(TAG, "IVAC SMS received but OTP format not recognized")
            return
        }

        val pending = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                sendOnce(context.applicationContext, otp)
            } catch (e: Exception) {
                Log.e(TAG, "OTP relay failed", e)

                showOtpNotification(
                    context,
                    "OTP Send Failed",
                    "OTP Worker-এ পাঠানো যায়নি। সংযোগ পরীক্ষা করুন।"
                )
            } finally {
                pending.finish()
            }
        }
    }

    private fun extractOtp(body: String): String? {

        val lower = body.lowercase()

        if (!lower.contains("for security") ||
            !lower.contains("the following sequence when prompted")
        ) return null

        val words = Regex(
            "(?i)(zero|one|two|three|four|five|six|seven|eight|nine)(?:[_\\s-]+(zero|one|two|three|four|five|six|seven|eight|nine)){5}"
        ).find(body)?.value ?: return null

        val numberMap = mapOf(
            "zero" to '0',
            "one" to '1',
            "two" to '2',
            "three" to '3',
            "four" to '4',
            "five" to '5',
            "six" to '6',
            "seven" to '7',
            "eight" to '8',
            "nine" to '9'
        )

        val parts = words.lowercase().split(Regex("[_\\s-]+"))

        if (parts.size != 6) return null

        val result = parts.map {
            numberMap[it] ?: return null
        }.joinToString("")

        return result.takeIf {
            it.matches(Regex("\\d{6}"))
        }
    }

    private fun securePrefs(context: Context) =
        EncryptedSharedPreferences.create(
            context,
            "ivac_secure_settings",
            MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )

    private fun sendOnce(context: Context, otp: String) {

        val p = securePrefs(context)

        val url = p.getString("worker_url", null)
        val token = p.getString("bridge_token", null)

        if (url.isNullOrBlank() || token.isNullOrBlank()) {
            showOtpNotification(
                context,
                "OTP Send Failed",
                "Worker URL অথবা Token সেট করা নেই।"
            )
            return
        }

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(otp.toByteArray())
            .joinToString("") { "%02x".format(it) }

        val now = System.currentTimeMillis()

        val old = p.getString("sent_hashes", "")
            .orEmpty()
            .split(",")
            .filter { it.contains(":") }

        val fresh = old.filter {
            now - (it.substringAfter(":").toLongOrNull() ?: 0L) <
                10 * 60 * 1000
        }

        if (fresh.any { it.substringBefore(":") == digest }) {
            showOtpNotification(
                context,
                "OTP Already Sent",
                "এই OTP ইতিমধ্যে পাঠানো হয়েছে।"
            )
            return
        }

        val conn = URL("$url/push")
            .openConnection() as HttpURLConnection

        try {

            conn.requestMethod = "POST"
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.doOutput = true

            conn.setRequestProperty(
                "Authorization",
                "Bearer $token"
            )

            conn.setRequestProperty(
                "Content-Type",
                "application/json"
            )

            val payload = JSONObject()
                .put("otp", otp)
                .toString()
                .toByteArray(Charsets.UTF_8)

            conn.outputStream.use {
                it.write(payload)
            }

            val code = conn.responseCode

            if (code in 200..299) {

                val updated = (fresh + "$digest:$now")
                    .takeLast(50)
                    .joinToString(",")

                p.edit()
                    .putString("sent_hashes", updated)
                    .apply()

                showOtpNotification(
                    context,
                    "OTP Sent Successfully",
                    "IVAC OTP Worker-এ সফলভাবে পাঠানো হয়েছে।"
                )

            } else if (code == 409) {

                showOtpNotification(
                    context,
                    "OTP Already Received",
                    "এই OTP আগে থেকেই Worker-এ রয়েছে।"
                )

            } else {

                Log.w(TAG, "Worker returned HTTP $code")

                showOtpNotification(
                    context,
                    "OTP Send Failed",
                    "Worker Error: HTTP $code"
                )
            }

        } finally {
            conn.disconnect()
        }
    }

    private fun showOtpNotification(
        context: Context,
        title: String,
        message: String
    ) {

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "Notification permission not granted")
            return
        }

        val notification = NotificationCompat.Builder(
            context,
            CHANNEL_ID
        )
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(message)
            )
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(
                System.currentTimeMillis().toInt(),
                notification
            )
        } catch (e: SecurityException) {
            Log.e(TAG, "Notification permission error", e)
        }
    }
}
