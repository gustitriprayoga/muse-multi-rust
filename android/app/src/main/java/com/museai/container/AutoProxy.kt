package com.museai.container

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.museai.container.ui.ProxyMode
import com.museai.container.ui.ProxySettings
import com.museai.container.ui.ProxyType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Mode proxy "Otomatis (bawaan)": endpoint bawaan ditanam di res/values/proxy_endpoints.xml.
 *
 * - Saat proses start (Application.onCreate, sebelum WebView pertama) kandidat pertama langsung
 *   dipasang ke ProxyController, jadi tidak ada request direct yang bocor.
 * - Proses BackgroundScope memeriksa kandidat aktif tiap [INTERVAL_MS] lewat jalur proxy itu
 *   sendiri (https://api.country.is). Bila mati/salah region, pindah ke kandidat berikutnya
 *   pada region yang sama, lalu region lain.
 * - Tidak memakai ForegroundService: cukup coroutine selama proses hidup.
 */
object AutoProxy {
    private const val TAG = "AutoProxy"
    private const val INTERVAL_MS = 5 * 60 * 1000L
    private const val PROBE_TIMEOUT_MS = 8000

    data class Endpoint(
        val region: String,
        val type: ProxyType,
        val host: String,
        val port: Int
    ) {
        val label: String get() = "$host:$port"
    }

    var statusText by mutableStateOf("Otomatis — menyiapkan…")
        private set
    var activeRegion by mutableStateOf<String?>(null)
        private set
    var activeLabel by mutableStateOf<String?>(null)
        private set
    var lastCheckText by mutableStateOf("")
        private set
    var isChecking by mutableStateOf(false)
        private set

    /** true bila AUTO menyerah dan memakai koneksi langsung (tanpa proxy). */
    var directMode by mutableStateOf(false)
        private set

    @Volatile
    var mode: ProxyMode = ProxyMode.AUTO
        private set

    private var appContext: Context? = null
    private var endpoints: List<Endpoint> = emptyList()
    private var activeIndex: Int = 0
    private var scope: CoroutineScope? = null

    /** Dipanggil dari Application.onCreate (dan aman dipanggil ulang). */
    fun start(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        endpoints = loadEndpoints(app)
        val settings = AccountRepository(app).loadProxySettings()
        mode = settings.mode
        if (mode == ProxyMode.AUTO && endpoints.isNotEmpty()) {
            activeIndex = 0
            Log.i(TAG, "start AUTO -> apply ${endpoints[0].label} sebelum WebView pertama")
            apply(endpoints[0])
            statusText = "Otomatis — memeriksa ${endpoints[0].label}…"
            launchLoop()
        } else if (mode == ProxyMode.MANUAL) {
            AppProxy.apply(settings)
            statusText = "Manual — proxy buatan sendiri"
        }
    }

    fun useAuto(context: Context) {
        mode = ProxyMode.AUTO
        directMode = false
        if (endpoints.isEmpty()) {
            appContext = context.applicationContext
            endpoints = loadEndpoints(context.applicationContext)
        }
        if (endpoints.isEmpty()) {
            statusText = "Otomatis: tidak ada kandidat proxy"
            return
        }
        activeIndex = 0
        apply(endpoints[0])
        statusText = "Otomatis — memeriksa ${endpoints[0].label}…"
        launchLoop()
        scope?.launch { refresh() }
    }

    fun useManual(settings: ProxySettings) {
        mode = ProxyMode.MANUAL
        statusText = "Manual — ${settings.type.label} ${settings.host}:${settings.port}"
        activeRegion = null
        activeLabel = null
        directMode = !settings.enabled || settings.host.isBlank()
        AppProxy.apply(settings)
    }

    private fun launchLoop() {
        if (scope != null) return
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        newScope.launch {
            delay(1200L)
            refresh()
            while (true) {
                delay(INTERVAL_MS)
                if (mode == ProxyMode.AUTO) refresh()
            }
        }
    }

    /** Periksa kandidat berurutan (region aktif dulu), pasang yang pertama sehat. */
    private suspend fun refresh() {
        if (mode != ProxyMode.AUTO) return
        isChecking = true
        val order = orderedEndpoints()
        for (ep in order) {
            val exit = probe(ep)
            if (exit == null) {
                Log.w(TAG, "health-check gagal: ${ep.region} ${ep.label}")
                continue
            }
            Log.i(TAG, "health-check OK: ${ep.region} ${ep.label} exit=$exit")
            activeIndex = endpoints.indexOf(ep)
            activeRegion = ep.region
            activeLabel = ep.label
            apply(ep)
            directMode = false
            statusText = "Aktif: ${ep.region} via $exit"
            lastCheckText = "Cek ${timestamp()} • ${endpoints.size} kandidat"
            isChecking = false
            return
        }
        Log.w(TAG, "semua kandidat proxy gagal — fallback ke koneksi langsung (tanpa proxy)")
        // Fallback direct: jangan biarkan app offline total saat semua endpoint mati.
        AppProxy.clear { _, _ -> }
        activeRegion = null
        activeLabel = null
        directMode = true
        statusText = "Otomatis: semua proxy mati — tanpa proxy (koneksi langsung)"
        lastCheckText = "Cek ${timestamp()} • gagal — direct"
        isChecking = false
    }

    private fun orderedEndpoints(): List<Endpoint> {
        val currentRegion = endpoints.getOrNull(activeIndex)?.region
        return if (currentRegion == null) {
            endpoints
        } else {
            endpoints.filter { it.region == currentRegion } +
                endpoints.filter { it.region != currentRegion }
        }
    }

    private fun apply(ep: Endpoint) {
        AppProxy.apply(
            ProxySettings(
                enabled = true,
                type = ep.type,
                host = ep.host,
                port = ep.port.toString(),
                mode = ProxyMode.AUTO
            )
        )
    }

    /** Kembalikan "ip (COUNTRY)" bila jalur proxy sehat dan region cocok; null bila gagal. */
    private fun probe(ep: Endpoint): String? = runCatching {
        val proxyType = if (ep.type == ProxyType.SOCKS) Proxy.Type.SOCKS else Proxy.Type.HTTP
        val proxy = Proxy(proxyType, InetSocketAddress(ep.host, ep.port))
        val conn = URL("https://api.country.is/").openConnection(proxy) as HttpURLConnection
        conn.connectTimeout = PROBE_TIMEOUT_MS
        conn.readTimeout = PROBE_TIMEOUT_MS
        conn.requestMethod = "GET"
        conn.setRequestProperty("Accept", "application/json")
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        val json = JSONObject(body)
        val country = json.optString("country")
        val ip = json.optString("ip")
        if (country.equals(ep.region, ignoreCase = true)) "$ip ($country)" else null
    }.onFailure { Log.w(TAG, "probe ${ep.label} error: ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()

    private fun loadEndpoints(context: Context): List<Endpoint> {
        val raw = context.resources.getStringArray(R.array.proxy_endpoints)
        return raw.mapNotNull { entry ->
            val parts = entry.split('|')
            if (parts.size != 3) return@mapNotNull null
            val region = parts[0].trim().uppercase(Locale.US)
            val type = if (parts[1].trim().equals("SOCKS", ignoreCase = true)) {
                ProxyType.SOCKS
            } else {
                ProxyType.HTTP
            }
            val hostPort = parts[2].trim()
            val colon = hostPort.lastIndexOf(':')
            if (colon <= 0) return@mapNotNull null
            val host = hostPort.substring(0, colon)
            val port = hostPort.substring(colon + 1).toIntOrNull() ?: return@mapNotNull null
            Endpoint(region, type, host, port)
        }
    }

    private fun timestamp(): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
}