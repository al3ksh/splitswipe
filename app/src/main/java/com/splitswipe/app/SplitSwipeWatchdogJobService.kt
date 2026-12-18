package com.splitswipe.app

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log

class SplitSwipeWatchdogJobService : JobService() {

    override fun onStartJob(params: JobParameters): Boolean {
        Log.d(TAG, "Watchdog job triggered")
        SplitSwipeManager.init(applicationContext)

        if (!SplitSwipeManager.shouldAttemptAutoStart()) {
            return false
        }

        SplitSwipeManager.runWatchdogCheck {
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        // Reschedule if the system interrupted the job before completion
        return true
    }

    companion object {
        private const val TAG = "SplitSwipeWatchdog"
        const val JOB_ID = 4107
    }
}
