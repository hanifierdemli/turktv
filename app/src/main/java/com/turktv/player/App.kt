package com.turktv.player

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            getSharedPreferences("crash", MODE_PRIVATE).edit()
                .putString("last", e.toString().take(180)).commit()
            previous?.uncaughtException(t, e)
        }
        TrustFix.install(this)
        Config.load(this)
        LibraryStore.loadInitial(this)
    }
}
