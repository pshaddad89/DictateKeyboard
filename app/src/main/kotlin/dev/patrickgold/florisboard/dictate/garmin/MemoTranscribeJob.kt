/*
 * Copyright (C) 2026 pshaddad89 (fork addition to Dictate by DevEmperor)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.dictate.garmin

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * FORK ADDITION (pshaddad89/DictateKeyboard): transcribes a memo as a system job, one job per memo.
 *
 * A memo arrives while the phone is in a pocket, and Android freezes a background app within seconds. A job
 * keeps it running for minutes, and comes back by itself when there was no connection.
 */
class MemoTranscribeJob : JobService() {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val running = ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val memoId = params.extras.getLong(EXTRA_ID)
        running[params.jobId] = scope.launch {
            val finished = MemoTranscriber.run(applicationContext, memoId)
            jobFinished(params, !finished)
        }
        return true
    }

    /** The system wants it to stop; true asks for another try. */
    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }

    companion object {
        private const val EXTRA_ID = "memo"
        private const val FIRST_JOB_ID = 1_470_000_000
        private const val RETRY_AFTER_MS = 30_000L

        fun schedule(context: Context, memoId: Long) {
            val builder = JobInfo.Builder(jobId(memoId), ComponentName(context, MemoTranscribeJob::class.java))
                .setExtras(PersistableBundle().apply { putLong(EXTRA_ID, memoId) })
            // Not waiting for a network here: the user may transcribe on the device itself.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setExpedited(true)
            } else {
                builder.setOverrideDeadline(0)
            }
            builder.setBackoffCriteria(RETRY_AFTER_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            scheduler(context).schedule(builder.build())
        }

        /** Picks up memos whose job got lost, for example when the app was updated or force-stopped. */
        fun scheduleMissing(context: Context) {
            val known = scheduler(context).allPendingJobs.mapTo(HashSet()) { it.id }
            MemoStore.get(context).memos.value
                .filter { it.pending && jobId(it.id) !in known }
                .forEach { schedule(context, it.id) }
        }

        fun cancel(context: Context, memoId: Long) = scheduler(context).cancel(jobId(memoId))

        private fun scheduler(context: Context) = context.getSystemService(JobScheduler::class.java)

        private fun jobId(memoId: Long) = FIRST_JOB_ID + (memoId % 100_000_000).toInt()
    }
}
