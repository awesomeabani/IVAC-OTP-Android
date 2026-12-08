package com.ivac.otp

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var connectionValue: TextView
    private lateinit var connectionMessage: TextView
    private lateinit var pendingValue: TextView
    private lateinit var failedValue: TextView
    private lateinit var latencyValue: TextView
    private lateinit var lastOtpValue: TextView
    private lateinit var lastOtpMessage: TextView
    private lateinit var urlInput: EditText
    private lateinit var tokenInput: EditText

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val handler = Handler(Looper.getMainLooper())

    private val refreshTask = object : Runnable {
        override fun run() {
            if (!isFinishing) {
                refreshDashboard()
                handler.postDelayed(this, 2000L)
            }
        }
    }

    private val dark: Boolean
        get() = OtpStore.prefs(this).getBoolean("dark_theme", false)

    private val pageBg: Int
        get() = if (dark) Color.rgb(13, 22, 34) else Color.rgb(244, 247, 251)

    private val surface: Int
        get() = if (dark) Color.rgb(25, 38, 54) else Color.WHITE

    private val primaryText: Int
        get() = if (dark) Color.rgb(238, 244, 250) else Color.rgb(24, 37, 54)

    private val mutedText: Int
        get() = if (dark) Color.rgb(165, 180, 198) else Color.rgb(105, 120, 138)

    private val borderColor: Int
        get() = if (dark) Color.rgb(54, 70, 89) else Color.rgb(224, 231, 239)

    private val accent = Color.rgb(255, 103, 31)
    private val green = Color.rgb(32, 157, 105)
    private val red = Color.rgb(218, 72, 72)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OtpStore.ensureNotificationChannel(this)
        buildDashboard()
        loadSavedSettings()
        refreshDashboard()

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                102
            )
        }

        testSavedConnection()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refreshTask)
        handler.post(refreshTask)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshTask)
        super.onPause()
    }

    private fun buildDashboard() {
        window.statusBarColor = if (dark) Color.rgb(13, 22, 34) else Color.rgb(244, 247, 251)
        window.navigationBarColor = if (dark) Color.rgb(13, 22, 34) else Color.rgb(244, 247, 251)
        if (Build.VERSION.SDK_INT >= 23) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(pageBg)
        }

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(28))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(24), dp(22), dp(22))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(11, 72, 83), Color.rgb(20, 42, 67))
            ).apply { cornerRadius = dp(24).toFloat() }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = "IVAC OTP BRIDGE"
            textSize = 23f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.035f
        }
        topRow.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val themeButton = TextView(this).apply {
            text = if (dark) "☀ Light" else "☾ Dark"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(13), dp(9), dp(13), dp(9))
            background = rounded(Color.argb(38, 255, 255, 255), 30, Color.argb(80, 255, 255, 255))
            setOnClickListener {
                OtpStore.prefs(this@MainActivity).edit()
                    .putString("draft_worker_url", urlInput.text.toString())
                    .putString("draft_bridge_token", tokenInput.text.toString())
                    .putBoolean("dark_theme", !dark)
                    .apply()
                recreate()
            }
        }
        topRow.addView(themeButton)

        header.addView(topRow)
        header.addView(makeText(
            "Secure • Private • One-time OTP delivery",
            14f,
            Color.rgb(211, 228, 235),
            false
        ).apply { setPadding(0, dp(9), 0, 0) })

        page.addView(header, fullWidth(bottom = 16))

        val connectionCard = card()
        connectionCard.addView(sectionLabel("WORKER CONNECTION"))
        connectionValue = makeText("Checking connection…", 19f, accent, true)
        connectionCard.addView(connectionValue)
        connectionMessage = makeText("Worker status will appear here.", 13f, mutedText, false)
        connectionMessage.setPadding(0, dp(5), 0, 0)
        connectionCard.addView(connectionMessage)
        page.addView(connectionCard, fullWidth(bottom = 12))

        val metricRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        pendingValue = makeText("0", 27f, primaryText, true)
        failedValue = makeText("0", 27f, primaryText, true)
        metricRow.addView(metricCard("PENDING QUEUE", pendingValue), weightedWidth(1f, end = 6))
        metricRow.addView(metricCard("FAILED QUEUE", failedValue), weightedWidth(1f, start = 6))
        page.addView(metricRow, fullWidth(bottom = 12))

        val activityCard = card()
        activityCard.addView(sectionLabel("LIVE OTP ACTIVITY"))
        lastOtpValue = makeText("No OTP received yet", 17f, primaryText, true)
        activityCard.addView(lastOtpValue)
        lastOtpMessage = makeText("Waiting for an IVACBD SMS.", 13f, mutedText, false)
        lastOtpMessage.setPadding(0, dp(5), 0, dp(14))
        activityCard.addView(lastOtpMessage)
        activityCard.addView(sectionLabel("LAST DELIVERY LATENCY"))
        latencyValue = makeText("—", 25f, green, true)
        activityCard.addView(latencyValue)
        page.addView(activityCard, fullWidth(bottom = 12))

        val settingsCard = card()
        settingsCard.addView(sectionLabel("WORKER SETTINGS"))
        settingsCard.addView(makeText("Worker URL", 13f, mutedText, true))
        urlInput = makeEditText("https://your-worker.workers.dev", false)
        settingsCard.addView(urlInput, fullWidth(bottom = 12))

        settingsCard.addView(makeText("Bridge Token", 13f, mutedText, true))
        tokenInput = makeEditText("Enter your private bridge token", true)
        settingsCard.addView(tokenInput, fullWidth(bottom = 14))

        settingsCard.addView(makeButton("Save & Test Connection") { saveAndTest() }, fullWidth(bottom = 9))
        settingsCard.addView(makeButton("Check SMS Permission") { requestSmsPermission() }, fullWidth(bottom = 9))
        settingsCard.addView(makeButton("Retry Failed OTP Requests") { retryFailedRequests() }, fullWidth())
        page.addView(settingsCard, fullWidth(bottom = 12))

        val note = makeText(
            "Privacy: OTP values are stored only in encrypted local storage while delivery is pending. OTP codes are never displayed in this dashboard or written to logs.",
            12f,
            mutedText,
            false
        )
        note.setPadding(dp(5), dp(5), dp(5), dp(8))
        page.addView(note, fullWidth())

        scroll.addView(page)
        setContentView(scroll)
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(17), dp(18), dp(17))
        background = rounded(surface, 22, borderColor)
        elevation = dp(2).toFloat()
    }

    private fun metricCard(label: String, value: TextView): LinearLayout {
        val box = card()
        box.addView(sectionLabel(label))
        box.addView(value)
        return box
    }

    private fun sectionLabel(value: String) = makeText(value, 11f, mutedText, true).apply {
        letterSpacing = 0.08f
        setPadding(0, 0, 0, dp(8))
    }

    private fun makeText(value: String, size: Float, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    private fun makeEditText(hintText: String, password: Boolean): EditText =
        EditText(this).apply {
            hint = hintText
            textSize = 14f
            setTextColor(primaryText)
            setHintTextColor(mutedText)
            setPadding(dp(13), dp(11), dp(13), dp(11))
            background = rounded(surface, 12, borderColor)
            inputType = if (password) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            isSingleLine = true
        }

    private fun makeButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(accent, 30, accent)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { action() }
        }

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), stroke)
        }

    private fun fullWidth(bottom: Int = 0) =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(bottom) }

    private fun weightedWidth(weight: Float, start: Int = 0, end: Int = 0) =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight).apply {
            marginStart = dp(start)
            marginEnd = dp(end)
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun loadSavedSettings() {
        val p = OtpStore.prefs(this)
        urlInput.setText(
            p.getString("draft_worker_url", null)
                ?: p.getString("worker_url", "") ?: ""
        )
        tokenInput.setText(
            p.getString("draft_bridge_token", null)
                ?: p.getString("bridge_token", "") ?: ""
        )
    }

    private fun refreshDashboard() {
        if (!::connectionValue.isInitialized) return

        val p = OtpStore.prefs(this)
        val snapshot = OtpStore.snapshot(this)

        pendingValue.text = snapshot.pendingCount.toString()
        failedValue.text = snapshot.failedCount.toString()
        latencyValue.text = if (snapshot.lastLatencyMs >= 0L) {
            "${snapshot.lastLatencyMs} ms"
        } else {
            "Not available"
        }

        lastOtpValue.text = when (snapshot.lastStatus) {
            "QUEUED" -> "OTP received • waiting for delivery"
            "SENDING" -> "OTP delivery in progress"
            "RETRYING" -> "Delivery retry scheduled"
            "DELIVERED" -> "OTP delivered to Worker"
            "ALREADY_ON_WORKER" -> "Worker already had this OTP"
            "FAILED" -> "OTP delivery failed"
            "RETRY_QUEUED" -> "Failed OTP queued for retry"
            else -> "No OTP received yet"
        }

        val timeText = if (snapshot.lastReceivedAt > 0L) {
            SimpleDateFormat("hh:mm:ss a", Locale.getDefault())
                .format(Date(snapshot.lastReceivedAt))
        } else {
            "No recent SMS"
        }
        lastOtpMessage.text = "${snapshot.lastMessage}\nReceived: $timeText"

        val connection = p.getString("worker_connection_status", "UNKNOWN") ?: "UNKNOWN"
        val detail = p.getString("worker_connection_message", "Save settings to test the Worker.") ?: ""
        connectionValue.text = when (connection) {
            "CONNECTED" -> "Connected"
            "CHECKING" -> "Checking…"
            "FAILED" -> "Connection failed"
            else -> "Not tested"
        }
        connectionValue.setTextColor(
            when (connection) {
                "CONNECTED" -> green
                "FAILED" -> red
                else -> accent
            }
        )
        connectionMessage.text = detail
    }

    private fun saveAndTest() {
        val workerUrl = urlInput.text.toString().trim().trimEnd('/')
        val token = tokenInput.text.toString().trim()

        val parsed = try { URL(workerUrl) } catch (_: Exception) { null }
        if (parsed == null || parsed.protocol != "https" || parsed.host.isBlank() ||
            token.length !in 32..128
        ) {
            connectionValue.text = "Invalid settings"
            connectionValue.setTextColor(red)
            connectionMessage.text = "Use a valid HTTPS Worker URL and a 32–128 character token."
            return
        }

        OtpStore.prefs(this).edit()
            .putString("worker_url", workerUrl)
            .putString("bridge_token", token)
            .putString("draft_worker_url", workerUrl)
            .putString("draft_bridge_token", token)
            .putString("worker_connection_status", "CHECKING")
            .putString("worker_connection_message", "Testing authenticated Worker endpoint…")
            .apply()

        refreshDashboard()
        testConnection(workerUrl, token)
    }

    private fun testSavedConnection() {
        val p = OtpStore.prefs(this)
        val workerUrl = p.getString("worker_url", null)
        val token = p.getString("bridge_token", null)
        if (workerUrl.isNullOrBlank() || token.isNullOrBlank()) return
        testConnection(workerUrl, token)
    }

    private fun testConnection(workerUrl: String, token: String) {
        OtpStore.prefs(this).edit()
            .putString("worker_connection_status", "CHECKING")
            .putString("worker_connection_message", "Testing authenticated Worker endpoint…")
            .apply()
        refreshDashboard()

        scope.launch {
            val error = withContext(Dispatchers.IO) {
                checkWorker(workerUrl, token)
            }
            val p = OtpStore.prefs(this@MainActivity)
            if (error == null) {
                p.edit()
                    .putString("worker_connection_status", "CONNECTED")
                    .putString("worker_connection_message", "Authenticated Worker endpoint responded successfully.")
                    .apply()
                OtpStore.showNotification(
                    this@MainActivity,
                    "Worker Connected",
                    "IVAC OTP Bridge is ready to receive IVACBD messages."
                )
            } else {
                p.edit()
                    .putString("worker_connection_status", "FAILED")
                    .putString("worker_connection_message", error)
                    .apply()
            }
            refreshDashboard()
        }
    }

    private fun checkWorker(workerUrl: String, token: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(workerUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                instanceFollowRedirects = false
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-store")
            }
            val code = connection.responseCode
            if (code == 200) null else "Worker returned HTTP $code. Check URL, token and Worker deployment."
        } catch (_: Exception) {
            "Could not reach Worker. Check internet connection and HTTPS URL."
        } finally {
            connection?.disconnect()
        }
    }

    private fun requestSmsPermission() {
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECEIVE_SMS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECEIVE_SMS),
                101
            )
        } else {
            connectionMessage.text = "SMS permission is enabled. Waiting for IVACBD messages."
        }
    }

    private fun retryFailedRequests() {
        val count = OtpWork.retryFailed(this)
        connectionMessage.text = if (count > 0) {
            "$count failed request(s) moved to the retry queue."
        } else {
            "No failed OTP requests are waiting."
        }
        refreshDashboard()
    }

    @Deprecated("Deprecated by Android API; retained for compatibility with minSdk 26.")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            connectionMessage.text = if (
                grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            ) {
                "SMS permission enabled."
            } else {
                "SMS permission was not granted."
            }
        } else if (requestCode == 102) {
            connectionMessage.text = if (
                grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            ) {
                "Notification permission enabled."
            } else {
                "Notification permission was not granted."
            }
        }
        refreshDashboard()
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshTask)
        scope.cancel()
        super.onDestroy()
    }
}
