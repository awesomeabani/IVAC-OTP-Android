
package com.ivac.otp

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.*
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var urlInput: EditText
    private lateinit var tokenInput: EditText
    private lateinit var settingsBox: LinearLayout

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val channelId = "ivac_bridge_notifications"

    private fun prefs() = EncryptedSharedPreferences.create(
        this,
        "ivac_secure_settings",
        MasterKey.Builder(this)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        createNotificationChannel()

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 32, 28, 28)
            setBackgroundColor(0xFFF3F6FB.toInt())
        }

        val title = TextView(this).apply {
            text = "IVAC OTP BRIDGE"
            textSize = 25f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFF155B91.toInt())
            setPadding(0, 12, 0, 8)
        }

        val subtitle = TextView(this).apply {
            text = "Automatic OTP Bridge"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(0xFF555555.toInt())
            setPadding(0, 0, 0, 24)
        }

        status = TextView(this).apply {
            text = "সংযোগের অবস্থা পরীক্ষা করা হচ্ছে..."
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(0xFF333333.toInt())
            setPadding(8, 18, 8, 20)
        }

        settingsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        urlInput = EditText(this).apply {
            hint = "Cloudflare Worker URL"
            gravity = Gravity.CENTER
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }

        tokenInput = EditText(this).apply {
            hint = "Bridge Token"
            gravity = Gravity.CENTER
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }

        val saveTest = Button(this).apply {
            text = "Save & Test Connection"
            setOnClickListener { saveAndTest() }
        }

        settingsBox.addView(label("Worker URL"))
        settingsBox.addView(urlInput, matchWidth())
        settingsBox.addView(label("Bridge Token"))
        settingsBox.addView(tokenInput, matchWidth())
        settingsBox.addView(saveTest, matchWidth())

        val permissionButton = Button(this).apply {
            text = "SMS Permission পরীক্ষা করুন"
            setOnClickListener { requestSmsPermission() }
        }

        outer.addView(title, matchWidth())
        outer.addView(subtitle, matchWidth())
        outer.addView(status, matchWidth())
        outer.addView(settingsBox, matchWidth())
        outer.addView(permissionButton, matchWidth())

        outer.addView(TextView(this).apply {
            text = "শুধু IVACBD SMS থেকে OTP গ্রহণ করা হবে।"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(0xFF666666.toInt())
            setPadding(8, 24, 8, 8)
        }, matchWidth())

        setContentView(outer)

        val p = prefs()
        urlInput.setText(p.getString("worker_url", "") ?: "")
        tokenInput.setText(p.getString("bridge_token", "") ?: "")

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                102
            )
        }

        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECEIVE_SMS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            status.text = "SMS পড়ার অনুমতি প্রয়োজন।"
        } else {
            status.text = "Worker সংযোগ পরীক্ষা হচ্ছে..."
            scope.launch { testSavedConnection() }
        }
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    private fun label(s: String) = TextView(this).apply {
        text = s
        textSize = 14f
        gravity = Gravity.CENTER
        setTypeface(null, Typeface.BOLD)
        setPadding(0, 12, 0, 5)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "IVAC OTP Bridge",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Connection and OTP notifications"
            }

            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun showNotification(title: String, message: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) return

        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()

        try {
            NotificationManagerCompat.from(this).notify(
                System.currentTimeMillis().toInt(),
                notification
            )
        } catch (e: SecurityException) {
            status.text = "Notification Permission দেওয়া নেই।"
        }
    }

    private fun requestSmsPermission() {
        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECEIVE_SMS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECEIVE_SMS),
                101
            )
        } else {
            status.text = "SMS Permission চালু আছে।"
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        when (requestCode) {
            101 -> {
                status.text = if (
                    grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
                ) {
                    "SMS Permission চালু হয়েছে।"
                } else {
                    "SMS Permission দেওয়া হয়নি।"
                }
            }

            102 -> {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    status.text = "Notification Permission চালু হয়েছে।"
                }
            }
        }
    }

    private fun saveAndTest() {
        val u = urlInput.text.toString().trim().trimEnd('/')
        val t = tokenInput.text.toString().trim()

        if (!u.startsWith("https://") ||
            !u.contains(".workers.dev") ||
            t.length !in 32..128
        ) {
            status.text = "সঠিক Worker URL এবং Token দিন।"
            showNotification("Connection Failed", "Worker URL অথবা Token সঠিক নয়।")
            return
        }

        prefs().edit()
            .putString("worker_url", u)
            .putString("bridge_token", t)
            .apply()

        status.text = "Worker সংযোগ পরীক্ষা হচ্ছে..."

        scope.launch {
            val result = withContext(Dispatchers.IO) {
                checkWorker(u, t)
            }

            if (result == null) {
                status.text = "Worker সংযোগ সফল। IVAC SMS-এর অপেক্ষায় আছে।"
                status.setTextColor(0xFF16803C.toInt())
                showNotification(
                    "Connection Successful",
                    "IVAC OTP Bridge Worker-এর সঙ্গে সংযুক্ত হয়েছে।"
                )
            } else {
                status.text = "সংযোগ ব্যর্থ: $result"
                status.setTextColor(0xFFCC2222.toInt())
                showNotification("Connection Failed", result)
            }
        }
    }

    private suspend fun testSavedConnection() {
        val p = prefs()
        val u = p.getString("worker_url", null)
        val t = p.getString("bridge_token", null)

        if (u.isNullOrBlank() || t.isNullOrBlank()) {
            status.text = "প্রথমে Worker URL ও Token সেট করুন।"
            return
        }

        val result = withContext(Dispatchers.IO) {
            checkWorker(u, t)
        }

        if (result == null) {
            status.text = "Worker সংযোগ সফল। IVAC SMS-এর অপেক্ষায় আছে।"
            status.setTextColor(0xFF16803C.toInt())
        } else {
            status.text = "Worker সংযোগ ব্যর্থ: $result"
            status.setTextColor(0xFFCC2222.toInt())
            showNotification("Connection Failed", result)
        }
    }

    private fun checkWorker(u: String, token: String): String? {
        var c: HttpURLConnection? = null

        return try {
            c = (URL(u).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 10000
                setRequestProperty("Authorization", "Bearer $token")
            }

            if (c.responseCode == 200) null
            else "HTTP ${c.responseCode}"

        } catch (e: Exception) {
            e.message ?: "Network Error"
        } finally {
            c?.disconnect()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
