package com.museai.container

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.museai.container.ui.ProxySettings
import java.util.concurrent.Executor

/**
 * Proxy level-app untuk SELURUH WebView aplikasi (semua akun sekaligus) memakai
 * androidx.webkit ProxyController. Bukan per akun: WebView tidak mendukung proxy per instance.
 *
 * Proxy manual adalah tunnel SSH seperti versi Windows: SshTunnel membuka HTTP proxy lokal
 * di 127.0.0.1, lalu WebView diarahkan ke HTTP proxy lokal itu. Host SSH tidak pernah dipakai
 * langsung sebagai proxy.
 *
 * Harus dipanggil di main thread. Bila konfigurasi tidak lengkap, override dibersihkan.
 */
object AppProxy {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executor { command -> mainHandler.post(command) }

    /** Kredensial HTTP proxy lama; dipertahankan untuk WebViewClient auth handler. */
    @Volatile
    var username: String = ""
        private set

    @Volatile
    var password: String = ""
        private set

    @Volatile
    var lastMessage: String = ""
        private set

    private var generation = 0

    fun isSupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)

    fun apply(settings: ProxySettings, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        mainHandler.post {
            if (!isSupported()) {
                onResult(false, "Proxy override tidak didukung WebView perangkat ini")
                return@post
            }
            val gen = ++generation
            if (!settings.enabled) {
                username = ""
                password = ""
                SshTunnel.stop()
                clearInternal { ok, message ->
                    lastMessage = message
                    onResult(ok, message)
                }
                return@post
            }
            val problem = SshTunnel.configProblem(settings)
            if (problem != null) {
                SshTunnel.stop()
                lastMessage = problem
                clearInternal { _, _ -> }
                onResult(false, problem)
                return@post
            }
            SshTunnel.start(settings) { ok, message, port ->
                mainHandler.post {
                    if (gen != generation) return@post
                    lastMessage = message
                    if (!ok) {
                        clearInternal { _, _ -> }
                        onResult(false, message)
                        return@post
                    }
                    runCatching {
                        // Tanpa addDirect(): bila tunnel gagal, koneksi ditolak, bukan direct.
                        val config = ProxyConfig.Builder()
                            .addProxyRule(SshTunnel.proxyUrl(port))
                            .build()
                        ProxyController.getInstance().setProxyOverride(config, executor) {
                            username = ""
                            password = ""
                            Log.i("AppProxy", "override aktif: HTTP proxy lokal port $port")
                            onResult(true, message)
                        }
                    }.onFailure {
                        Log.w("AppProxy", "gagal apply override: ${it.message}")
                        lastMessage = it.message ?: "Gagal menerapkan proxy"
                        onResult(false, lastMessage)
                    }
                }
            }
        }
    }

    fun clear(onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        mainHandler.post {
            generation++
            username = ""
            password = ""
            SshTunnel.stop()
            clearInternal { ok, message ->
                lastMessage = message
                onResult(ok, message)
            }
        }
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