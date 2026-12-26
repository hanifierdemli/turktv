package com.turktv.player

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        TrustFix.install(this)
        Config.load(this)
        LibraryStore.loadInitial(this)
    }
}
