package com.ivac.otp

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject
import java.security.MessageDigest

object OtpStore {

    private const val PREFS_NAME = "ivac_secure_settings"
    private const val CHANNEL_ID = "ivac_bridge_notifications"
    private const val TEN_MINUTES = 10 * 60 * 1000L
    private val lock = Any()

    enum class QueueKind { QUEUED, DUPLICATE_SENT, ALREADY_QUEUED }

    data class QueueResult(val kind: QueueKind, val id: String? = null)

    data class Snapshot(
        val pendingCount: Int,
        val failedCount: Int,
        val lastStatus: String,
        val lastMessage: String,
        val lastReceivedAt: Long,
        val lastLatencyMs: Long
    )

    fun prefs(context: Context): SharedPreferences =
        EncryptedSharedPreferences.create(
            context.applicationContext,
            PREFS_NAME,
            MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )

    fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    fun queue(context: Context, otp: String): QueueResult = synchronized(lock) {
        val p = prefs(context)
        val hash = sha256(otp)
        val now = System.currentTimeMillis()

        val freshSent = p.getString("sent_hashes", "")
            .orEmpty()
            .split(",")
            .mapNotNull { entry ->
                val parts = entry.split(":")
                if (parts.size != 2) null
                else {
                    val time = parts[1].toLongOrNull() ?: return@mapNotNull null
                    if (now - time < TEN_MINUTES) entry else null
                }
            }

        p.edit().putString("sent_hashes", freshSent.joinToString(",")).apply()

        if (freshSent.any { it.substringBefore(":") == hash }) {
            return@synchronized QueueResult(QueueKind.DUPLICATE_SENT)
        }

        val pending = parseIds(p.getString("pending_ids", ""))
        val failed = parseIds(p.getString("failed_ids", ""))
        for (existingId in (pending + failed).distinct()) {
            val raw = p.getString(itemKey(existingId), null) ?: continue
            val existingHash = try { JSONObject(raw).optString("hash") } catch (_: Exception) { "" }
            if (existingHash == hash) {
                return@synchronized QueueResult(QueueKind.ALREADY_QUEUED, existingId)
            }
        }

        val id = java.util.UUID.randomUUID().toString()
        val record = JSONObject()
            .put("otp", otp)
            .put("hash", hash)
            .put("receivedAt", now)
            .put("receivedElapsed", SystemClock.elapsedRealtime())
            .toString()

        pending.add(id)
        p.edit()
            .putString(itemKey(id), record)
            .putString("pending_ids", pending.joinToString(","))
            .putString("last_otp_status", "QUEUED")
            .putString("last_otp_message", "IVACBD OTP received and stored securely for delivery.")
            .putLong("last_otp_received_at", now)
            .putLong("last_otp_latency_ms", -1L)
            .commit()

        QueueResult(QueueKind.QUEUED, id)
    }

    fun getRecord(context: Context, id: String): JSONObject? {
        val raw = prefs(context).getString(itemKey(id), null) ?: return null
        return try { JSONObject(raw) } catch (_: Exception) { null }
    }

    fun markSending(context: Context) {
        prefs(context).edit()
            .putString("last_otp_status", "SENDING")
            .putString("last_otp_message", "Sending OTP to the authenticated Worker endpoint.")
            .apply()
    }

    fun markRetrying(context: Context, message: String) {
        prefs(context).edit()
            .putString("last_otp_status", "RETRYING")
            .putString("last_otp_message", message)
            .apply()
    }

    fun complete(context: Context, id: String, alreadyOnWorker: Boolean) = synchronized(lock) {
        val p = prefs(context)
        val record = getRecord(context, id)
        val hash = record?.optString("hash").orEmpty()
        val receivedElapsed = record?.optLong("receivedElapsed", -1L) ?: -1L
        val latency = if (receivedElapsed > 0L && SystemClock.elapsedRealtime() >= receivedElapsed) {
            SystemClock.elapsedRealtime() - receivedElapsed
        } else {
            -1L
        }

        val pending = parseIds(p.getString("pending_ids", ""))
        val failed = parseIds(p.getString("failed_ids", ""))
        pending.remove(id)
        failed.remove(id)

        val now = System.currentTimeMillis()
        val sent = p.getString("sent_hashes", "").orEmpty()
            .split(",")
            .filter { it.contains(":") && now - (it.substringAfter(":").toLongOrNull() ?: 0L) < TEN_MINUTES }
            .toMutableList()

        if (hash.isNotBlank()) {
            sent.removeAll { it.substringBefore(":") == hash }
            sent.add("$hash:$now")
        }

        p.edit()
            .remove(itemKey(id))
            .putString("pending_ids", pending.joinToString(","))
            .putString("failed_ids", failed.joinToString(","))
            .putString("sent_hashes", sent.takeLast(50).joinToString(","))
            .putString("last_otp_status", if (alreadyOnWorker) "ALREADY_ON_WORKER" else "DELIVERED")
            .putString(
                "last_otp_message",
                if (alreadyOnWorker) "Worker acknowledged that this OTP was already present or consumed."
                else "Worker acknowledged successful OTP delivery."
            )
            .putLong("last_otp_latency_ms", latency)
            .apply()
    }

    fun markFailed(context: Context, id: String, message: String) = synchronized(lock) {
        val p = prefs(context)
        val pending = parseIds(p.getString("pending_ids", ""))
        val failed = parseIds(p.getString("failed_ids", ""))
        pending.remove(id)
        if (p.contains(itemKey(id)) && !failed.contains(id)) failed.add(id)

        p.edit()
            .putString("pending_ids", pending.joinToString(","))
            .putString("failed_ids", failed.joinToString(","))
            .putString("last_otp_status", "FAILED")
            .putString("last_otp_message", message.take(240))
            .apply()
    }

    fun retryFailed(context: Context): List<String> = synchronized(lock) {
        val p = prefs(context)
        val failed = parseIds(p.getString("failed_ids", ""))
        val pending = parseIds(p.getString("pending_ids", ""))
        val retryIds = failed.filter { p.contains(itemKey(it)) }

        retryIds.forEach { id ->
            if (!pending.contains(id)) pending.add(id)
        }
        p.edit()
            .putString("failed_ids", (failed - retryIds.toSet()).joinToString(","))
            .putString("pending_ids", pending.joinToString(","))
            .putString("last_otp_status", if (retryIds.isNotEmpty()) "RETRY_QUEUED" else p.getString("last_otp_status", ""))
            .putString("last_otp_message", if (retryIds.isNotEmpty()) "Failed requests moved back to the delivery queue." else "No failed requests.")
            .apply()
        retryIds
    }

    fun snapshot(context: Context): Snapshot {
        val p = prefs(context)
        return Snapshot(
            pendingCount = parseIds(p.getString("pending_ids", "")).size,
            failedCount = parseIds(p.getString("failed_ids", "")).size,
            lastStatus = p.getString("last_otp_status", "NONE") ?: "NONE",
            lastMessage = p.getString("last_otp_message", "Waiting for an IVACBD SMS.") ?: "",
            lastReceivedAt = p.getLong("last_otp_received_at", 0L),
            lastLatencyMs = p.getLong("last_otp_latency_ms", -1L)
        )
    }

    fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            val channel = android.app.NotificationChannel(
                CHANNEL_ID,
                "IVAC OTP Bridge",
                android.app.NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "OTP delivery and Worker connection status"
            }
            manager.createNotificationChannel(channel)
        }
    }

    fun showNotification(context: Context, title: String, message: String) {
        ensureNotificationChannel(context)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) return

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(
                (System.currentTimeMillis() and 0x7fffffff).toInt(),
                notification
            )
        } catch (_: SecurityException) {
            // Notification permission can be revoked while the app is running.
        }
    }

    private fun parseIds(value: String?): MutableList<String> =
        value.orEmpty().split(",").filter { it.isNotBlank() }.distinct().toMutableList()

    private fun itemKey(id: String) = "otp_item_$id"
}
