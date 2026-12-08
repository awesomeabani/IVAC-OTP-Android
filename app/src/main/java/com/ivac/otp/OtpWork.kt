package com.ivac.otp

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

object OtpWork {

    fun enqueue(context: Context, id: String) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<OtpDeliveryWorker>()
            // Only the encrypted queue record ID is stored in WorkManager's input data.
            .setInputData(workDataOf("otp_id" to id))
            .setConstraints(constraints)
            .setBackoffCriteria(
                BackoffPolicy.LINEAR,
                10,
                TimeUnit.SECONDS
            )
            .build()

        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(
                "ivac-otp-$id",
                ExistingWorkPolicy.KEEP,
                request
            )
    }

    fun retryFailed(context: Context): Int {
        val ids = OtpStore.retryFailed(context)
        ids.forEach { enqueue(context, it) }
        return ids.size
    }
}
