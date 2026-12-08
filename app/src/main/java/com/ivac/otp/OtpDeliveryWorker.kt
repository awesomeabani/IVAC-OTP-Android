package com.ivac.otp

import android.content.Context
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class OtpDeliveryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val MAX_ATTEMPTS = 8
    }

    override suspend fun doWork(): Result {
        val id = inputData.getString("otp_id") ?: return Result.failure()
        val record = OtpStore.getRecord(applicationContext, id) ?: return Result.success()

        val otp = record.optString("otp")
        if (!otp.matches(Regex("\\d{6}"))) {
            OtpStore.markFailed(applicationContext, id, "Stored OTP record is invalid.")
            OtpStore.showNotification(applicationContext, "OTP Delivery Failed", "Stored OTP record is invalid.")
            return Result.failure()
        }

        val prefs = OtpStore.prefs(applicationContext)
        val workerUrl = prefs.getString("worker_url", null)?.trimEnd('/')
        val token = prefs.getString("bridge_token", null)

        if (workerUrl.isNullOrBlank() || token.isNullOrBlank()) {
            OtpStore.markFailed(applicationContext, id, "Worker URL or Bridge Token is not configured.")
            OtpStore.showNotification(applicationContext, "OTP Delivery Failed", "Set the Worker URL and Bridge Token, then retry.")
            return Result.failure()
        }

        if (!workerUrl.startsWith("https://", ignoreCase = true)) {
            OtpStore.markFailed(applicationContext, id, "Worker URL must use HTTPS.")
            return Result.failure()
        }

        OtpStore.markSending(applicationContext)
        var connection: HttpURLConnection? = null

        return try {
            connection = (URL("$workerUrl/push").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 10000
                doOutput = true
                instanceFollowRedirects = false
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-store")
            }

            val payload = JSONObject().put("otp", otp).toString()
                .toByteArray(Charsets.UTF_8)

            connection.outputStream.use { output ->
                output.write(payload)
                output.flush()
            }

            val code = connection.responseCode
            val responseBody = try {
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            } catch (_: Exception) {
                ""
            }

            when {
                code in 200..299 -> {
                    val accepted = try {
                        JSONObject(responseBody).optBoolean("ok", false)
                    } catch (_: Exception) {
                        false
                    }

                    if (accepted) {
                        OtpStore.complete(applicationContext, id, alreadyOnWorker = false)
                        OtpStore.showNotification(
                            applicationContext,
                            "OTP Delivered",
                            "IVAC OTP was acknowledged by the Worker."
                        )
                        Result.success()
                    } else {
                        retryOrFail(id, "Worker response did not confirm OTP acceptance.")
                    }
                }

                code == 409 -> {
                    // The Worker already has this OTP or has already processed it.
                    OtpStore.complete(applicationContext, id, alreadyOnWorker = true)
                    OtpStore.showNotification(
                        applicationContext,
                        "OTP Already Acknowledged",
                        "Worker confirmed that this OTP was already received."
                    )
                    Result.success()
                }

                code == 408 || code == 429 || code in 500..599 -> {
                    retryOrFail(id, "Temporary Worker error: HTTP $code.")
                }

                else -> {
                    OtpStore.markFailed(
                        applicationContext,
                        id,
                        "Worker rejected the request: HTTP $code. Check the URL and token."
                    )
                    OtpStore.showNotification(
                        applicationContext,
                        "OTP Delivery Failed",
                        "Worker returned HTTP $code. Fix settings and retry the failed request."
                    )
                    Result.failure()
                }
            }
        } catch (_: IOException) {
            retryOrFail(id, "Network error while sending OTP. Retry scheduled.")
        } catch (_: Exception) {
            retryOrFail(id, "Unexpected delivery error. Retry scheduled.")
        } finally {
            connection?.disconnect()
        }
    }

    private fun retryOrFail(id: String, message: String): Result {
        return if (runAttemptCount < MAX_ATTEMPTS - 1) {
            OtpStore.markRetrying(applicationContext, message)
            Result.retry()
        } else {
            OtpStore.markFailed(applicationContext, id, "Retry limit reached. $message")
            OtpStore.showNotification(
                applicationContext,
                "OTP Added to Failed Queue",
                "Automatic retries ended. Check settings and use Retry Failed OTP Requests."
            )
            Result.failure()
        }
    }
}
