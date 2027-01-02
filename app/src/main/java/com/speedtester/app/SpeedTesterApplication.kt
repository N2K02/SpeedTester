package com.speedtester.app

import android.app.Application

/** Initialize the single process controller so scheduled checks use the same guard
 * even when no Activity has been launched. */
class SpeedTesterApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        LiveUpdater.init(this)
    }
}
