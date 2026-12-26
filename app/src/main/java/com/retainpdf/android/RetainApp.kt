package com.retainpdf.android

import android.app.Application

class RetainApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: RetainApp
            private set
    }
}
