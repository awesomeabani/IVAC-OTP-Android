package com.ivac.otp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log

class SmsReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "IVACOTP"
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
            Log.w(TAG, "IVAC SMS received but OTP format was not recognized")
            return
        }

        try {
            val result = OtpStore.queue(context.applicationContext, otp)
            when (result.kind) {
                OtpStore.QueueKind.QUEUED -> {
                    val id = result.id
                    if (id != null) {
                        OtpWork.enqueue(context.applicationContext, id)
                        OtpStore.showNotification(
                            context,
                            "IVAC OTP Received",
                            "OTP was securely queued for one-time Worker delivery."
                        )
                    }
                }

                OtpStore.QueueKind.DUPLICATE_SENT -> {
                    OtpStore.showNotification(
                        context,
                        "Duplicate OTP Ignored",
                        "This OTP was already acknowledged recently."
                    )
                }

                OtpStore.QueueKind.ALREADY_QUEUED -> {
                    // The existing WorkManager request owns this queued OTP.
                    OtpStore.showNotification(
                        context,
                        "OTP Already Queued",
                        "This OTP is already waiting for delivery or manual retry."
                    )
                }
            }
        } catch (e: Exception) {
            // Never log the OTP or SMS body.
            Log.e(TAG, "Could not securely queue IVAC OTP", e)
            OtpStore.showNotification(
                context,
                "OTP Queue Error",
                "OTP could not be stored securely. Open the app and check settings."
            )
        }
    }

    private fun extractOtp(body: String): String? {
        val lower = body.lowercase()
        if (!lower.contains("for security") ||
            !lower.contains("the following sequence when prompted")
        ) return null

        val word = "(zero|one|two|three|four|five|six|seven|eight|nine)"
        val match = Regex("(?i)$word(?:[\\s_-]+$word){5}").find(body)?.value ?: return null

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

        val parts = match.lowercase().split(Regex("[\\s_-]+"))
        if (parts.size != 6) return null

        val digits = parts.map { numberMap[it] ?: return null }.joinToString("")
        return digits.takeIf { it.matches(Regex("\\d{6}")) }
    }
}
