package com.museai.container

import android.app.Application

class MuseApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Proxy manual (bila user mengaktifkannya) dipasang sebelum WebView pertama dibuat.
        // Default mati: tanpa pengaturan proxy, aplikasi memakai koneksi langsung.
        val settings = AccountRepository(this).loadProxySettings()
        if (settings.enabled && settings.host.isNotBlank()) {
            AppProxy.apply(settings)
        }
    }
}