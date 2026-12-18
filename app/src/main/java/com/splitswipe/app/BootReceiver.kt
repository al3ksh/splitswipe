package com.splitswipe.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        Log.i(TAG, "BOOT_COMPLETED received")
        SplitSwipeManager.init(context.applicationContext)

        val pendingResult = goAsync()
        SplitSwipeManager.onBootCompleted {
            pendingResult.finish()
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
