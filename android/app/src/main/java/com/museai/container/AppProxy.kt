package com.museai.container

import android.os.Handler
import android.util.Log
import android.os.Looper
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.museai.container.ui.ProxySettings
import com.museai.container.ui.ProxyType
import java.util.concurrent.Executor

/**
 * Proxy level-app untuk SELURUH WebView aplikasi (semua akun sekaligus) memakai
 * androidx.webkit ProxyController. Bukan per akun: WebView tidak mendukung proxy per instance.
 *
 * Harus dipanggil di main thread. Bila host kosong/port tidak valid, override dibersihkan
 * (tidak crash).
 */
object AppProxy {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executor { command -> mainHandler.post(command) }

    /** Kredensial proxy terakhir, dipakai WebViewClient.onReceivedHttpAuthRequest (HTTP proxy). */
    @Volatile
    var username: String = ""
        private set

    @Volatile
    var password: String = ""
        private set

    fun isSupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)

    fun apply(settings: ProxySettings, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        mainHandler.post {
            if (!isSupported()) {
                onResult(false, "Proxy override tidak didukung WebView perangkat ini")
                return@post
            }
            val host = settings.host.trim()
            val port = settings.port.trim().toIntOrNull() ?: 0
            if (!settings.enabled || host.isEmpty() || port !in 1..65535) {
                username = ""
                password = ""
                clearInternal(onResult)
                return@post
            }
            runCatching {
                val scheme = if (settings.type == ProxyType.SOCKS) "socks" else "http"
                // Tanpa addDirect(): bila proxy gagal, koneksi ditolak, bukan jatuh ke direct
                // (mode Otomatis tidak boleh membocorkan request langsung).
                val config = ProxyConfig.Builder()
                    .addProxyRule("$scheme://$host:$port")
                    .build()
                ProxyController.getInstance().setProxyOverride(config, executor) {
                    username = settings.username
                    password = settings.password
                    Log.i("AppProxy", "override aktif: $scheme://$host:$port")
                    onResult(true, "$scheme://$host:$port")
                }
            }.onFailure {
                Log.w("AppProxy", "gagal apply: ${it.message}")
                onResult(false, it.message ?: "Gagal menerapkan proxy")
            }
        }
    }

    fun clear(onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        mainHandler.post { clearInternal(onResult) }
    }

    private fun clearInternal(onResult: (Boolean, String) -> Unit) {
        runCatching {
            if (!isSupported()) {
                onResult(false, "Proxy override tidak didukung WebView perangkat ini")
                return@runCatching
            }
            ProxyController.getInstance().clearProxyOverride(executor) {
                onResult(true, "Proxy dimatikan — koneksi langsung")
            }
        }.onFailure { onResult(false, it.message ?: "Gagal mematikan proxy") }
    }
}
