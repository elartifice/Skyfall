package dev.skyfall

import android.app.Application
import android.content.Context
import dev.skyfall.runtime.SkyfallRuntime
import dev.skyfall.update.AppUpdater

class SkyfallApp : Application() {
    lateinit var runtime: SkyfallRuntime
        private set
    lateinit var updater: AppUpdater
        private set

    override fun onCreate() {
        super.onCreate()
        updater = AppUpdater(this)
        runtime = SkyfallRuntime(this)
        runtime.start()
        updater.checkOnStart()
    }

    companion object {
        fun from(context: Context): SkyfallApp = context.applicationContext as SkyfallApp
    }
}
