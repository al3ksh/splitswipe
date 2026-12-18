package com.splitswipe.app

import android.app.Application

class SplitSwipeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SplitSwipeManager.init(this)
    }
}
