package com.shanchi.assistant

import android.app.Application
import com.shanchi.assistant.core.di.AppContainer
import com.shanchi.assistant.execution.AppForegroundTracker

class ShanchiApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(AppForegroundTracker)
        container = AppContainer(this)
    }
}
