package com.martin.ruby.reminders

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * A safety net for reminders: every 15 minutes (WorkManager's shortest), fires any time reminder
 * whose alarm didn't go off. The alarm is still what makes them go off on time; this only makes
 * sure a lost or held-back alarm can't leave a reminder waiting forever.
 */
object ReminderCatchUp {

    private const val WORK_NAME = "reminder-catch-up"

    /** Scheduling again changes nothing. */
    fun ensureScheduled(context: Context) {
        val request = PeriodicWorkRequestBuilder<ReminderCatchUpWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

class ReminderCatchUpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { ReminderStore(applicationContext).catchUp("the 15-minute check ran") }
        return Result.success()
    }
}
