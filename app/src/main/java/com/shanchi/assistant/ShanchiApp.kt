package com.shanchi.assistant

import android.app.Application
import com.shanchi.assistant.core.di.AppContainer

class ShanchiApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
