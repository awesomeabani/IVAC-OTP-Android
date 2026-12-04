package com.ivac.otp

import android.Manifest
import android.app.Activity
import android.os.Bundle
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.app.ActivityCompat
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

    private fun prefs() = EncryptedSharedPreferences.create(
        this, "ivac_secure_settings",
        MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
            setBackgroundColor(0xFFF3F6FB.toInt())
        }
        val title = TextView(this).apply {
            text = "IVAC OTP BRIDGE"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFF155B91.toInt())
        }
        val subtitle = TextView(this).apply {
            text = "শুধু IVACBD SMS থেকে ৬ সংখ্যার OTP পাঠাবে"
            textSize = 14f
            setPadding(0, 8, 0, 20)
        }
        status = TextView(this).apply {
            text = "সংযোগের অবস্থা পরীক্ষা করা হয়নি"
            textSize = 14f
            setPadding(0, 12, 0, 16)
        }
        settingsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        urlInput = EditText(this).apply {
            hint = "Cloudflare Worker URL"
            inputType =  android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        tokenInput = EditText(this).apply {
            hint = "Bridge Token"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val saveTest = Button(this).apply {
            text = "Save & Test Connection"
            setOnClickListener { saveAndTest() }
        }
        settingsBox.addView(label("Worker URL"))
        settingsBox.addView(urlInput)
        settingsBox.addView(label("Bridge Token"))
        settingsBox.addView(tokenInput)
        settingsBox.addView(saveTest)
        val permissionButton = Button(this).apply {
            text = "SMS Permission দিন"
            setOnClickListener { requestSmsPermission() }
        }
        outer.addView(title)
        outer.addView(subtitle)
        outer.addView(status)
        outer.addView(settingsBox)
        outer.addView(permissionButton)
        outer.addView(TextView(this).apply {
            text = "নিয়ম: Sender ID IVACBD হতে হবে এবং SMS-এ “for security” ও “the following sequence when prompted” থাকতে হবে।"
            textSize = 12f
            setPadding(0, 22, 0, 0)
        })
        setContentView(outer)

        val p = prefs()
        urlInput.setText(p.getString("worker_url", "") ?: "")
        tokenInput.setText(p.getString("bridge_token", "") ?: "")
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECEIVE_SMS) != PackageManager.PERMISSION_GRANTED) {
            status.text = "SMS পড়ার অনুমতি প্রয়োজন। নিচের বোতামে চাপুন।"
        } else {
            status.text = "SMS permission দেওয়া আছে। Worker সংযোগ পরীক্ষা করা হচ্ছে…"
            scope.launch { testSavedConnection() }
        }
    }

    private fun label(s: String) = TextView(this).apply {
        text = s; textSize = 13f; setTypeface(null, Typeface.BOLD)
        setPadding(0, 10, 0, 4)
    }

    private fun requestSmsPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECEIVE_SMS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECEIVE_SMS), 101)
        } else status.text = "SMS permission আগে থেকেই দেওয়া আছে।"
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            status.text = "SMS permission চালু হয়েছে।"
        } else if (requestCode == 101) status.text = "SMS permission না দিলে স্বয়ংক্রিয় OTP গ্রহণ করা যাবে না।"
    }

    private fun saveAndTest() {
        val u = urlInput.text.toString().trim().trimEnd('/')
        val t = tokenInput.text.toString().trim()
        if (!u.startsWith("https://") || !u.contains(".workers.dev") || t.length !in 32..128) {
            status.text = "সঠিক HTTPS workers.dev URL এবং ৩২–১২৮ অক্ষরের token দিন।"
            return
        }
        prefs().edit().putString("worker_url", u).putString("bridge_token", t).apply()
        status.text = "সংযোগ পরীক্ষা হচ্ছে…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { checkWorker(u, t) }
            if (result == null) {
                status.text = "সংযোগ সফল। Worker URL ও Token নিরাপদে সংরক্ষিত।"
                settingsBox.visibility = View.GONE
            } else {
                status.text = "সংযোগ ব্যর্থ: $result\nURL/Token ঠিক করে আবার চেষ্টা করুন।"
                settingsBox.visibility = View.VISIBLE
            }
        }
    }

    private suspend fun testSavedConnection() {
        val p = prefs()
        val u = p.getString("worker_url", null)
        val t = p.getString("bridge_token", null)
        if (u.isNullOrBlank() || t.isNullOrBlank()) {
            status.text = "প্রথমে Worker URL ও Bridge Token সেট করুন।"
            settingsBox.visibility = View.VISIBLE
            return
        }
        val result = withContext(Dispatchers.IO) { checkWorker(u, t) }
        if (result == null) {
            status.text = "Worker সংযোগ সফল। IVACBD SMS-এর অপেক্ষায় আছে।"
            settingsBox.visibility = View.GONE
        } else {
            status.text = "Worker সংযোগ ব্যর্থ: $result"
            settingsBox.visibility = View.VISIBLE
        }
    }

    private fun checkWorker(u: String, token: String): String? {
        var c: HttpURLConnection? = null
        return try {
            c = (URL(u).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"; connectTimeout = 10000; readTimeout = 10000
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (c.responseCode == 200) null else "HTTP ${c.responseCode}"
        } catch (e: Exception) { e.message ?: "Network error" }
        finally { c?.disconnect() }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
