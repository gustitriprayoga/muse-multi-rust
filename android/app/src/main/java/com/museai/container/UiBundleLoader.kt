package com.museai.container

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Loader UI bundle lokal (tahap awal): dashboard/sidebar dimuat dari
 * filesDir/ui-bundle bila ada, dengan fallback ke aset bawaan.
 * Belum memakai server; hanya loader + pengecekan versi bundle.
 */
class UiBundleLoader(context: Context) {
    private val appContext = context.applicationContext

    data class Bundle(
        val html: String,
        val version: Int,
        val source: Source
    ) {
        enum class Source { LOCAL, ASSET, NONE }
    }

    private fun bundleDir(): File = File(appContext.filesDir, DIR)

    fun localVersion(): Int {
        val manifest = File(bundleDir(), MANIFEST)
        if (!manifest.exists()) return 0
        return runCatching {
            JSONObject(manifest.readText()).optInt("version", 0)
        }.getOrDefault(0)
    }

    fun load(assetFallbackPath: String = "ui/dashboard.html"): Bundle {
        val dir = bundleDir()
        val localHtml = File(dir, ENTRY)
        val localVersion = localVersion()
        if (localVersion > 0 && localHtml.exists()) {
            val html = runCatching { localHtml.readText() }.getOrNull()
            if (!html.isNullOrBlank()) {
                return Bundle(html, localVersion, Bundle.Source.LOCAL)
            }
        }
        val asset = runCatching {
            appContext.assets.open(assetFallbackPath).bufferedReader().use { it.readText() }
        }.getOrNull()
        return if (asset.isNullOrBlank()) {
            Bundle("", 0, Bundle.Source.NONE)
        } else {
            Bundle(asset, assetVersion(), Bundle.Source.ASSET)
        }
    }

    /** Bundle diterima sebagai teks HTML + manifest; version harus lebih tinggi dari yang aktif. */
    fun install(html: String, manifestJson: String): Boolean {
        if (html.isBlank()) return false
        val version = runCatching { JSONObject(manifestJson).optInt("version", 0) }.getOrDefault(0)
        if (version <= localVersion()) return false
        val dir = bundleDir()
        if (!dir.exists() && !dir.mkdirs()) return false
        val tmp = File(dir, "$ENTRY.tmp")
        if (!runCatching { tmp.writeText(html) }.isSuccess) return false
        val target = File(dir, ENTRY)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.delete()
            return false
        }
        runCatching { File(dir, MANIFEST).writeText(manifestJson) }
        return true
    }

    private fun assetVersion(): Int = runCatching {
        val raw = appContext.assets.open("ui/manifest.json").bufferedReader().use { it.readText() }
        JSONObject(raw).optInt("version", 1)
    }.getOrDefault(1)

    companion object {
        private const val DIR = "ui-bundle"
        private const val ENTRY = "dashboard.html"
        private const val MANIFEST = "manifest.json"
    }
}