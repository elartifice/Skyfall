package dev.skyfall

import android.app.Application
import android.content.Context
import dev.skyfall.runtime.SkyfallRuntime

class SkyfallApp : Application() {
    lateinit var runtime: SkyfallRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        runtime = SkyfallRuntime(this)
        runtime.start()
    }

    companion object {
        fun from(context: Context): SkyfallApp = context.applicationContext as SkyfallApp
    }
}
