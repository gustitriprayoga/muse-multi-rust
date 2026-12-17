package com.museai.container

import android.app.Application

class MuseApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Proxy bawaan dipasang sebelum WebView pertama dibuat (termasuk setelah proses restart).
        AutoProxy.start(this)
    }
}