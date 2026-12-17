package com.museai.container

import org.json.JSONObject

enum class UpdateDecision {
    UP_TO_DATE,
    DOWNLOAD,
    ALREADY_DOWNLOADED,
    OFFLINE
}

data class ReleaseInfo(
    val versionCode: Int?,
    val versionName: String,
    val apkUrl: String?,
    val apkSizeBytes: Long?,
    val sha256: String?,
    val notes: String
) {
    fun sizeLabel(): String {
        val bytes = apkSizeBytes ?: return ""
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(java.util.Locale.US, "%.1f MB", mb)
    }
}

/**
 * Logika murni update APK: bisa diuji tanpa Android/network.
 * Aturan: cek maksimal sekali per 24 jam, unduh hanya bila versi rilis lebih baru
 * dari versi terpasang dan belum pernah diunduh.
 */
object UpdateLogic {

    /** Cek hanya dipicu tombol; tidak ada throttle waktu atau pengecekan otomatis. */
    const val RATE_LIMIT_MESSAGE = "Batas cek versi tercapai, coba lagi nanti."

    fun isRateLimited(status: Int, remainingHeader: String?): Boolean =
        status == 403 || status == 429 || remainingHeader == "0"

    fun decide(
        installedCode: Int,
        latestCode: Int?,
        downloadedCode: Int,
        online: Boolean
    ): UpdateDecision {
        if (!online) return UpdateDecision.OFFLINE
        if (latestCode == null || latestCode <= installedCode) return UpdateDecision.UP_TO_DATE
        if (latestCode == downloadedCode) return UpdateDecision.ALREADY_DOWNLOADED
        return UpdateDecision.DOWNLOAD
    }

    /** 1.9.2 -> 10902, 2.0 -> 20000. Fallback bila release tidak menyebut versionCode. */
    fun versionNameToCode(name: String?): Int? {
        val digits = (name ?: "").trim().removePrefix("v").removePrefix("V")
        val match = Regex("^(\\d{1,3})(?:\\.(\\d{1,2}))?(?:\\.(\\d{1,2}))?").find(digits) ?: return null
        val major = match.groupValues.getOrNull(1)?.toIntOrNull() ?: return null
        val minor = match.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
        val patch = match.groupValues.getOrNull(3)?.toIntOrNull() ?: 0
        if (major <= 0) return null
        return major * 10000 + minor * 100 + patch
    }

    fun versionCodeFromText(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val match = Regex("(?i)(?:versioncode|version-code|vc)[^0-9]{0,8}(\\d{2,8})").find(text)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun sha256FromText(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = Regex("(?i)sha-?256[^0-9a-f]{0,12}([0-9a-f]{64})").find(text)
        return match?.groupValues?.getOrNull(1)?.lowercase()
    }

    fun parseRelease(json: String?): ReleaseInfo? {
        if (json.isNullOrBlank()) return null
        return runCatching {
            val obj = JSONObject(json)
            val tag = obj.optString("tag_name", "")
            val name = obj.optString("name", "")
            val body = obj.optString("body", "")
            val assets = obj.optJSONArray("assets")
            var apkUrl: String? = null
            var apkName = ""
            var apkSize: Long? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val assetName = asset.optString("name", "")
                    if (!assetName.endsWith(".apk", ignoreCase = true)) continue
                    if (apkUrl == null || assetName.contains("android", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url", "").takeIf { it.isNotBlank() }
                        apkName = assetName
                        apkSize = asset.optLong("size", 0L).takeIf { it > 0L }
                        if (assetName.contains("android", ignoreCase = true)) break
                    }
                }
            }
            // versionCode eksplisit wajib; fallback nama versi hanya untuk tampilan,
            // bukan untuk memutuskan unduh (bisa salah bila skema versionCode berbeda).
            val code = versionCodeFromText(body)
                ?: versionCodeFromText(apkName)
                ?: versionCodeFromText(obj.optString("release_notes", ""))
            val versionName = tag.removePrefix("v").ifBlank { name }
            ReleaseInfo(
                versionCode = code,
                versionName = versionName,
                apkUrl = apkUrl,
                apkSizeBytes = apkSize,
                sha256 = sha256FromText(body),
                notes = body
            )
        }.getOrNull()
    }
}