
package com.ivac.otp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import java.util.Locale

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
            .lowercase(Locale.ROOT)

        // Accept IVAC and IVACBD named senders.
        val isNamedSender = normalizedSender in setOf(
            "ivac",
            "ivacbd"
        )

        // Accept numeric senders only with IVAC message marker.
        val isNumericSender =
            normalizedSender.isNotEmpty() &&
            normalizedSender.all { it.isDigit() }

        if (!isNamedSender && !isNumericSender) {
            Log.d(TAG, "Unsupported SMS sender")
            return
        }

        if (isNumericSender &&
            !Regex("""(?i)\(\s*IVACBD\s*\)""").containsMatchIn(body)
        ) {
            Log.d(TAG, "Numeric sender: IVAC marker missing")
            return
        }

        val otp = extractOtp(body)

        if (otp == null) {
            Log.w(TAG, "IVAC SMS received but OTP format was not recognized")
            return
        }

        try {

            val result = OtpStore.queue(
                context.applicationContext,
                otp
            )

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
                    OtpStore.showNotification(
                        context,
                        "OTP Already Queued",
                        "This OTP is already waiting for delivery."
                    )
                }
            }

        } catch (e: Exception) {

            Log.e(TAG, "Could not securely queue IVAC OTP", e)

            OtpStore.showNotification(
                context,
                "OTP Queue Error",
                "OTP could not be stored securely. Open the app and check settings."
            )
        }
    }

    private fun extractOtp(body: String): String? {

        val lower = body.lowercase(Locale.ROOT)

        if (!lower.contains("for security") ||
            !lower.contains("the following sequence when prompted")
        ) return null

        val validWord =
            "(?:zero|one|two|three|four|five|six|seven|eight|nine)"

        val allWords =
            "(?:zero|one|two|three|four|five|six|seven|eight|nine|ten)"

        val separator = """[\s_-]+"""

        val otpRegex = Regex(
            """(?i)(?<![A-Za-z0-9])$validWord(?:$separator$validWord){5}(?![A-Za-z0-9])"""
        )

        val previousWordRegex = Regex(
            """(?i)(?<![A-Za-z0-9])$allWords$separator"""
        )

        val nextWordRegex = Regex(
            """(?i)^$separator$allWords(?![A-Za-z0-9])"""
        )

        val match = otpRegex.findAll(body).firstOrNull { candidate ->

            val before = body.substring(0, candidate.range.first)
            val after = body.substring(candidate.range.last + 1)

            val previous = previousWordRegex
                .findAll(before)
                .lastOrNull()
                ?.range?.last == before.lastIndex

            val next = nextWordRegex.containsMatchIn(after)

            !previous && !next

        } ?: return null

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

        val parts = match.value.split(Regex("""[\s_-]+"""))

        if (parts.size != 6) return null

        val digits = parts.map {
            numberMap[it.lowercase(Locale.ROOT)] ?: return null
        }.joinToString("")

        return digits.takeIf {
            it.length == 6 && it.all { digit -> digit.isDigit() }
        }
    }
}
