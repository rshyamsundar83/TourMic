package com.tripmic.app

import android.app.Application

class TripMicApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ConfigRepo.init(this)
        Translate.init(this)
    }
}
